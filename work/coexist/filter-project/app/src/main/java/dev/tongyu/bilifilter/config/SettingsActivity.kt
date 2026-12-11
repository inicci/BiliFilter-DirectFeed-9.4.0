package dev.tongyu.bilifilter.config

import android.app.Activity
import android.content.Intent
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import dev.tongyu.bilifilter.engine.FilterEngine
import dev.tongyu.bilifilter.engine.CardCategory
import dev.tongyu.bilifilter.engine.Rules
import java.text.DateFormat
import java.util.Date

/** A launcher activity in the module APK. All controls belong to this process. */
class SettingsActivity : Activity() {
    private val store by lazy { RuleStore.get(this) }
    private lateinit var form: LinearLayout
    private lateinit var countLabel: TextView
    private lateinit var requestLabel: TextView
    private lateinit var startupLabel: TextView
    private lateinit var exitButton: Button
    private var exitText: String? = null
    private var nextViewId = 0x100
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = updateStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "B站拦截规则"
        val rules = try {
            RuleCodec.decode(store.snapshot())
        } catch (e: Exception) {
            Log.d("BiliFilter", "Cannot open saved rules")
            Toast.makeText(this, "读取规则失败，请重新检查设置", Toast.LENGTH_LONG).show()
            Rules(enabled = false)
        }
        form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(24))
            isFocusableInTouchMode = true
        }
        setContentView(ScrollView(this).apply {
            id = nextViewId++
            isFillViewport = true
            addView(form)
        })
        countLabel = TextView(this).also {
            it.textSize = 18f
            form.addView(it)
        }
        requestLabel = TextView(this).also { form.addView(it) }
        startupLabel = TextView(this).also { form.addView(it) }
        exitButton = Button(this).apply {
            text = "查看上次退出记录"
            visibility = android.view.View.GONE
            setOnClickListener {
                val summary = exitText ?: return@setOnClickListener
                android.app.AlertDialog.Builder(this@SettingsActivity).setTitle("DirectFeed 主进程")
                    .setMessage(summary).setPositiveButton("关闭", null)
                    .setNeutralButton("复制记录") { _, _ ->
                        getSystemService(android.content.ClipboardManager::class.java)
                            .setPrimaryClip(android.content.ClipData.newPlainText("DirectFeed", summary))
                    }.show()
            }
        }
        form.addView(exitButton)
        val enabled = toggle("启用过滤", rules.enabled)
        val home = toggle("首页推荐", rules.homeEnabled)
        val fetchCount = number("首页推荐每次请求的原始卡片数（1–${Rules.MAX_HOME_FETCH}）", rules.homeFetchCount)
        val homeCategories = categorySwitches("首页", CardCategory.home, rules.homeCategories)
        val story = toggle("竖屏 Story", rules.storyEnabled)
        val storyCategories = categorySwitches("Story", CardCategory.story, rules.storyCategories)
        val keywords = lines("标题关键词（每行一个）", rules.titleKeywords)
        val regexes = lines("标题正则（每行一个）", rules.titleRegexes)
        val uploaders = lines("UP 主黑名单（每行一个）", rules.blockedUploaders)
        val fuzzy = toggle("UP 主名称使用包含匹配", rules.fuzzyUploader)
        val limit = EditText(this).apply {
            id = nextViewId++
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine()
            setText(rules.maxAutoLoads.toString())
        }
        label("Story 连续自动加载上限（1–3 次）", limit.id)
        form.addView(limit)
        form.addView(Button(this).apply {
            text = "保存规则"
            setOnClickListener {
                val count = fetchCount.text.toString().toIntOrNull()
                if (count == null || count !in 1..Rules.MAX_HOME_FETCH) {
                    fetchCount.error = "请输入 1 到 ${Rules.MAX_HOME_FETCH} 之间的整数"
                    fetchCount.requestFocus()
                    return@setOnClickListener
                }
                val maxLoads = limit.text.toString().toIntOrNull()
                if (maxLoads == null || maxLoads !in 1..3) {
                    limit.error = "请输入 1 到 3 之间的整数"
                    limit.requestFocus()
                    return@setOnClickListener
                }
                val edited = Rules(
                    enabled = enabled.isChecked, homeEnabled = home.isChecked,
                    storyEnabled = story.isChecked, titleKeywords = entries(keywords),
                    titleRegexes = entries(regexes), blockedUploaders = entries(uploaders),
                    fuzzyUploader = fuzzy.isChecked, maxAutoLoads = maxLoads, homeFetchCount = count,
                    homeCategories = checkedMask(homeCategories), storyCategories = checkedMask(storyCategories)
                )
                val invalid = FilterEngine(edited).invalidRegexes.firstOrNull()
                if (invalid != null) {
                    regexes.error = "无效正则：$invalid"
                    regexes.requestFocus()
                    return@setOnClickListener
                }
                try {
                    store.save(edited)
                    grantHostAccess()
                    updateStatus()
                    Toast.makeText(this@SettingsActivity, "规则已保存", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Log.d("BiliFilter", "Cannot save rules")
                    Toast.makeText(this@SettingsActivity, "保存失败，请重试", Toast.LENGTH_LONG).show()
                }
            }
        })
    }

    override fun onStart() {
        super.onStart()
        grantHostAccess()
        contentResolver.registerContentObserver(RuleContract.uri, false, observer)
        updateStatus()
    }

    override fun onStop() {
        contentResolver.unregisterContentObserver(observer)
        super.onStop()
    }

    private fun grantHostAccess() {
        try {
            grantUriPermission(RuleContract.HOST, RuleContract.uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            grantUriPermission(RuleContract.HOST, RuleContract.changes, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: RuntimeException) {
            Log.d("BiliFilter", "Could not grant rules URI to Bilibili", e)
        }
    }

    private fun updateStatus() {
        exitText = null
        startupLabel.text = try {
            val receipt = store.runtime.last()
            if (receipt == null) {
                "尚未收到当前版本的 B 站主进程启动报告"
            } else {
                exitText = receipt.previousExit
                val time = DateFormat.getDateTimeInstance().format(Date(receipt.recordedAt))
                val outcome = if (receipt.failed) " · 初始化异常" else ""
                "上次主进程回报 $time（PID ${receipt.pid}）$outcome\n首页 ${receipt.home.label} · Story ${receipt.story.label}"
            }
        } catch (e: Exception) {
            Log.d("BiliFilter", "Cannot read startup status", e)
            "启动记录暂不可用"
        }
        exitButton.visibility = if (exitText == null) android.view.View.GONE else android.view.View.VISIBLE
        requestLabel.text = try {
            if (store.hostRequestedRules()) "B 站已通过规则接口请求当前配置"
            else "尚未收到 B 站对当前配置的接口请求"
        } catch (e: Exception) {
            Log.d("BiliFilter", "Cannot read rules request status", e)
            "规则请求状态暂不可用"
        }
        countLabel.text = try {
            "累计拦截 ${store.total()} 个视频"
        } catch (e: Exception) {
            Log.d("BiliFilter", "Cannot read block count", e)
            "累计拦截次数暂时不可用"
        }
    }

    private fun toggle(caption: String, checked: Boolean) = Switch(this).apply {
        id = nextViewId++
        text = caption
        isChecked = checked
        minHeight = dp(48)
        form.addView(this)
    }

    private fun number(caption: String, value: Int) = EditText(this).apply {
        id = nextViewId++
        label(caption, id)
        inputType = InputType.TYPE_CLASS_NUMBER
        setSingleLine()
        setText(value.toString())
        form.addView(this)
    }

    private fun categorySwitches(scene: String, categories: List<CardCategory>, mask: Int) =
        categories.associateWith { toggle("$scene · 屏蔽${it.label}", (mask and it.bit) != 0) }

    private fun checkedMask(fields: Map<CardCategory, Switch>) =
        fields.entries.fold(0) { mask, (category, field) -> if (field.isChecked) mask or category.bit else mask }

    private fun lines(caption: String, values: List<String>) = EditText(this).apply {
        id = nextViewId++
        label(caption, id)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        gravity = Gravity.TOP or Gravity.START
        minLines = 2
        setText(values.joinToString("\n"))
        form.addView(this)
    }

    private fun label(caption: String, target: Int) {
        form.addView(TextView(this).apply {
            text = caption
            labelFor = target
            setPadding(0, dp(12), 0, 0)
        })
    }

    private fun entries(field: EditText) =
        field.text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()

    private fun dp(value: Int) = (resources.displayMetrics.density * value + .5f).toInt()
}
