package com.ft.sdk.sessionreplay.compose.internal.reflection

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ModifierInfo
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier.isAbstract
import java.util.concurrent.ConcurrentHashMap

/** Read BasicText's draw-time color without linking the SDK to newer Compose classes. */
internal class TextColorReader(elementType: Class<*>, fieldName: String = "color") {
    private val colorField = try {
        elementType.getDeclaredFieldSafe(fieldName, isCritical = false)
    } catch (_: LinkageError) {
        null
    }

    // ColorProducer returns an unboxed Color. Kotlin mangles the method name.
    private val produceColor = try {
        colorField?.type?.takeIf { it.isInterface }?.declaredMethods?.singleOrNull {
            isAbstract(it.modifiers) && it.returnType == java.lang.Long.TYPE &&
                it.parameterTypes.isEmpty() && (it.name == "invoke" || it.name.startsWith("invoke-"))
        }
    } catch (_: SecurityException) {
        null
    } catch (_: LinkageError) {
        null
    }

    fun read(element: Any): Color? {
        val producer = colorField?.getSafe(element) ?: return null
        val color = try {
            if (producer is Function0<*>) {
                producer.invoke() as? Color
            } else {
                (produceColor?.invoke(producer) as? Long)?.let { Color(it.toULong()) }
            }
        } catch (e: InvocationTargetException) {
            (e.cause as? Error)?.let { throw it }
            null
        } catch (_: IllegalAccessException) {
            null
        } catch (_: RuntimeException) {
            // A host callback may fail outside its normal draw pass.
            null
        }
        return color?.takeUnless { it == Color.Unspecified }
    }

    companion object {
        private const val PREFIX = "androidx.compose.foundation.text.modifiers."
        private val readers = ConcurrentHashMap<Class<*>, TextColorReader>()

        fun resolve(modifiers: List<ModifierInfo>): Color? {
            for (info in modifiers) {
                val element = info.modifier
                val type = element.javaClass
                when (type.name) {
                    PREFIX + "TextStringSimpleElement",
                    PREFIX + "TextAnnotatedStringElement",
                    PREFIX + "SelectableTextAnnotatedStringElement" -> {
                        // Cache metadata only. The same producer can return a new color each frame.
                        return readers.getOrPut(type) { TextColorReader(type) }.read(element)
                    }
                }
            }
            return null
        }
    }
}
