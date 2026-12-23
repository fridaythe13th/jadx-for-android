package io.jadxdroid

import jadx.api.JavaClass
import jadx.api.JavaField
import jadx.api.JavaMethod
import jadx.api.JavaNode
import jadx.core.dex.instructions.args.ArgType
import jadx.core.dex.instructions.args.PrimitiveType

/** Hook templates like the "copy as frida / xposed snippet" actions of jadx-gui. They use the original names from the dex. */
object Snippets {
    private fun raw(c: JavaClass) = c.classNode.classInfo.makeRawFullName()
    private fun esc(s: String) = buildString {
        for (ch in s) if (ch == '\\' || ch == '"' || ch == '\'') append('\\').append(ch)
        else if (ch.code in 32..126) append(ch) else append("\\u%04x".format(ch.code))
    }

    private fun ident(s: String) = s.map { if (it.code < 128 && it.isJavaIdentifierPart()) it else '_' }.joinToString("")
        .let { if (it.isEmpty() || it[0].isDigit()) "_$it" else it }

    /** Class.getName() form: int, java.lang.String, [I, [Ljava.lang.String; */
    private fun typeName(t: ArgType): String = when {
        t.isArray -> "[" + t.arrayElement.let { e ->
            when {
                e.isArray -> typeName(e)
                e.isPrimitive -> e.primitiveType.shortName
                else -> "L${typeName(e)};"
            }
        }
        t.isPrimitive -> t.primitiveType.longName
        else -> t.`object`
    }

    fun frida(n: JavaNode): String? = when (n) {
        is JavaClass -> fridaClass(n)
        is JavaField -> {
            val f = n.fieldNode
            // Frida prefixes a field with "_" when a method has the same name
            val name = (if (f.parentClass.methods.any { it.methodInfo.name == f.fieldInfo.name }) "_" else "") + f.fieldInfo.name
            val v = ident(n.declaringClass.name)
            if (f.isStatic) "${fridaClass(n.declaringClass)}\nconsole.log($v[\"${esc(name)}\"].value);"
            else "// $v is an instance of ${raw(n.declaringClass)}\nconsole.log(this[\"${esc(name)}\"].value);"
        }
        is JavaMethod -> {
            val m = n.methodNode
            val info = m.methodInfo
            if (info.isClassInit) null else {
                val v = ident(n.declaringClass.name)
                val name = if (info.isConstructor) "\$init" else info.name
                val overload = if (m.parentClass.methods.count { it.methodInfo.name == info.name } > 1)
                    info.argumentsTypes.joinToString(", ", ".overload(", ")") { "'${esc(typeName(it))}'" } else ""
                val args = info.argumentsTypes.indices.map { "a$it" }
                val list = args.joinToString(", ")
                val log = args.joinToString(", ") { "$it=\${$it}" }
                val key = "\"${esc(name)}\""
                val body = if (info.returnType == ArgType.VOID) "    this[$key]($list);\n"
                else "    let result = this[$key]($list);\n    console.log(`$v.${esc(name)} result=\${result}`);\n    return result;\n"
                "${fridaClass(n.declaringClass)}\n$v[$key]$overload.implementation = function ($list) {\n" +
                    "    console.log(`$v.${esc(name)} is called: $log`);\n$body};"
            }
        }
        else -> null
    }

    private fun fridaClass(c: JavaClass) = "let ${ident(c.name)} = Java.use(\"${esc(raw(c))}\");"

    fun xposed(n: JavaNode): String? = when (n) {
        is JavaClass -> "Class<?> ${ident(n.name)}Class = XposedHelpers.findClass(\"${esc(raw(n))}\", classLoader);"
        is JavaMethod -> {
            val info = n.methodNode.methodInfo
            if (info.isClassInit) null else {
                val types = info.argumentsTypes.joinToString("") { (if (it.isPrimitive) it.primitiveType.longName + ".class" else "\"${esc(xposedType(it))}\"") + ", " }
                val start = if (info.isConstructor) "findAndHookConstructor(\"${esc(raw(n.declaringClass))}\", classLoader, "
                else "findAndHookMethod(\"${esc(raw(n.declaringClass))}\", classLoader, \"${esc(info.name)}\", "
                "XposedHelpers.$start${types}new XC_MethodHook() {\n    @Override\n" +
                    "    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {\n        super.beforeHookedMethod(param);\n    }\n\n" +
                    "    @Override\n    protected void afterHookedMethod(MethodHookParam param) throws Throwable {\n        super.afterHookedMethod(param);\n    }\n});"
            }
        }
        else -> null
    }

    private fun xposedType(t: ArgType): String = if (t.isArray) xposedType(t.arrayElement) + "[]" else typeName(t)
}
