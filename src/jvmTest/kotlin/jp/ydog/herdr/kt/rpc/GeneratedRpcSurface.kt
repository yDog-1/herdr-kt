package jp.ydog.herdr.kt.rpc

import jp.ydog.herdr.kt.rpc.generated.TemplatesRpc
import jp.ydog.herdr.kt.rpc.generated.UnsupportedRpcMethods
import java.nio.file.Path
import kotlin.jvm.java
import kotlin.jvm.kotlin
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.KVisibility
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.valueParameters

private const val GENERATED_PACKAGE = "jp/ydog/herdr/kt/rpc/generated"
private const val GENERATED_JAVA_PACKAGE = "jp.ydog.herdr.kt.rpc.generated"
private const val HERDR_SESSION = "jp.ydog.herdr.kt.session.HerdrSession"
private const val RESULT_ACCESSOR_NAME = "result"

/** An RPC-shaped wire name, so class constants outside the contract are ignored. */
private val RPC_NAME = Regex("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]+)+")

/**
 * Inspect the compiled public bindings.
 *
 * The object names come from the generated package directory, not from a
 * method-name list, so a binding the schema does not pin still shows up.
 */
internal fun compiledRpcSurface(): RpcSurface =
    RpcSurface(
        declarations =
            generatedRpcClasses().associate { kclass ->
                val objectName = kclass.simpleName ?: error("generated RPC class has no simple name")
                objectName to describeRpc(kclass)
            },
        refusals = UnsupportedRpcMethods.reasons,
    )

private fun generatedRpcClasses(): List<KClass<*>> {
    val directory =
        TemplatesRpc::class.java.classLoader.getResource(GENERATED_PACKAGE)
            ?: error("cannot find the generated RPC package on the test classpath: $GENERATED_PACKAGE")
    check(directory.protocol == "file") {
        "the generated RPC package is not an exploded directory: $directory"
    }
    val simpleNames =
        Path
            .of(directory.toURI())
            .toFile()
            .listFiles { file -> file.name.endsWith("Rpc.class") }
            ?.map { it.name.removeSuffix(".class") }
            ?.sorted()
            .orEmpty()
    check(simpleNames.isNotEmpty()) { "no generated RPC declarations in $directory" }
    return simpleNames.map { Class.forName("$GENERATED_JAVA_PACKAGE.$it").kotlin }
}

private fun describeRpc(kclass: KClass<*>): DeclaredRpc {
    val functions = kclass.declaredMemberFunctions.filter { it.visibility == KVisibility.PUBLIC }
    val callable =
        functions.firstOrNull { it.isSuspend }?.let { function ->
            val parameters = function.valueParameters
            DeclaredCallable(
                functionName = function.name,
                takesSession = parameters.firstOrNull()?.type?.isHerdrSession() == true,
                takesTransport = parameters.firstOrNull()?.type?.render() == "ByteStreamTransport",
                hasLimits =
                    parameters.lastOrNull()?.let {
                        it.name == "limits" && it.type.render() == "SessionLimits" && it.isOptional
                    } == true,
                params =
                    parameters
                        .drop(1)
                        .filterNot { parameter ->
                            kclass.simpleName == "HelloRpc" && parameter.name == "limits"
                        }.map { parameter ->
                            DeclaredParam(
                                name = parameter.name.orEmpty(),
                                type = parameter.type.render(),
                                hasDefault = parameter.isOptional,
                            )
                        },
                resultType = function.returnType.render(),
            )
        }
    val resultAccessor =
        functions.firstOrNull { !it.isSuspend && it.name == RESULT_ACCESSOR_NAME }?.let { function ->
            DeclaredResultAccessor(function.returnType.render())
        }
    val selected = setOfNotNull(callable?.functionName, resultAccessor?.let { RESULT_ACCESSOR_NAME })
    return DeclaredRpc(
        objectName = kclass.simpleName.orEmpty(),
        isPublicObject = kclass.visibility == KVisibility.PUBLIC && kclass.objectInstance != null,
        callable = callable,
        resultAccessor = resultAccessor,
        wireNames = rpcNamesInClassFile(kclass),
        otherFunctions = functions.map { it.name }.filter { it !in selected },
    )
}

private fun KType.isHerdrSession(): Boolean = (classifier as? KClass<*>)?.qualifiedName == HERDR_SESSION

internal fun KType.render(): String {
    val base =
        when (val classifier = classifier) {
            is KClass<*> -> classifier.simpleName ?: classifier.qualifiedName ?: classifier.toString()
            null -> "*"
            else -> classifier.toString()
        }
    val text =
        if (arguments.isEmpty()) {
            base
        } else {
            base + arguments.joinToString(", ", "<", ">") { argument -> argument.type?.render() ?: "*" }
        }
    return if (isMarkedNullable) "$text?" else text
}

/** Read the RPC-shaped string constants the compiled declaration carries. */
private fun rpcNamesInClassFile(kclass: KClass<*>): Set<String> {
    val resource = "${kclass.simpleName}.class"
    val bytes =
        kclass.java.getResourceAsStream(resource)?.use { stream -> stream.readBytes() }
            ?: error("cannot read the class file of $resource")
    return constantPoolStrings(bytes).filter { RPC_NAME.matches(it) }.toSet()
}

private fun constantPoolStrings(bytes: ByteArray): List<String> {
    check(bytes.size > 10) { "class file is too short" }
    val count = unsignedShort(bytes, 8)
    var offset = 10
    val strings = mutableListOf<String>()
    var index = 1
    while (index < count) {
        check(offset < bytes.size) { "class file constant pool is truncated" }
        val tag = bytes[offset].toInt() and 0xFF
        offset += 1
        when (tag) {
            1 -> {
                val length = unsignedShort(bytes, offset)
                offset += 2
                check(offset + length <= bytes.size) { "class file Utf8 constant is truncated" }
                strings += String(bytes, offset, length, Charsets.UTF_8)
                offset += length
            }

            7, 8, 16, 19, 20 -> {
                offset += 2
            }

            15 -> {
                offset += 3
            }

            3, 4, 9, 10, 11, 12, 17, 18 -> {
                offset += 4
            }

            5, 6 -> {
                offset += 8
                index += 1
            }

            else -> {
                error("unsupported class file constant pool tag $tag")
            }
        }
        index += 1
    }
    return strings
}

private fun unsignedShort(
    bytes: ByteArray,
    offset: Int,
): Int {
    check(offset + 1 < bytes.size) { "class file is truncated at $offset" }
    return ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
}
