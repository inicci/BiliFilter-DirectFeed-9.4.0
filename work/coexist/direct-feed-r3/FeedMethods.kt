package dev.tongyu.bilifilter.hook

import java.lang.reflect.Method

private val parameterType = Regex("""\[*([ZBCSIJFD]|L[^;]+;)""")

private fun typeFor(code: String, loader: ClassLoader): Class<*> = when (code) {
    "Z" -> java.lang.Boolean.TYPE
    "B" -> java.lang.Byte.TYPE
    "C" -> java.lang.Character.TYPE
    "S" -> java.lang.Short.TYPE
    "I" -> java.lang.Integer.TYPE
    "J" -> java.lang.Long.TYPE
    "F" -> java.lang.Float.TYPE
    "D" -> java.lang.Double.TYPE
    "V" -> java.lang.Void.TYPE
    else -> Class.forName((if (code.startsWith("[")) code else code.removePrefix("L").removeSuffix(";"))
        .replace('/', '.'), false, loader)
}

internal fun feedMethod(descriptor: String, loader: ClassLoader): Method {
    val end = descriptor.indexOf(";->")
    val args = descriptor.indexOf('(', end)
    val close = descriptor.indexOf(')', args)
    val type = typeFor(descriptor.substring(0, end + 1), loader)
    val parameters = descriptor.substring(args + 1, close)
    val pieces = parameterType.findAll(parameters).map { it.value }.toList()
    check(pieces.joinToString("") == parameters)
    val method = type.getDeclaredMethod(descriptor.substring(end + 3, args), *pieces.map { typeFor(it, loader) }.toTypedArray())
    check(method.returnType == typeFor(descriptor.substring(close + 1), loader))
    method.isAccessible = true
    return method
}

