package com.kevin.legion.ui.theme.soft

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The type scale comes up whichever of its classes the app touches first. A class initialises once
 * per class loader, so each case loads this package into a fresh loader and enters by a different
 * door. Matrix mode never reads [SoftTypography] (its look keeps Figtree), so its first touch is
 * [SoftLegionType] (`LegionType.stamp` under `SoftTheme`) or [TypesetType] itself.
 */
class TypesetTypeInitOrderTest {

    @Test
    fun `the scale comes up when TypesetType is touched first`() = assertScaleFrom(TYPESET_TYPE)

    @Test
    fun `the scale comes up when SoftLegionType is touched first, as Matrix mode does`() =
        assertScaleFrom("$PACKAGE.SoftLegionType")

    @Test
    fun `the scale comes up when SoftTypography is touched first, as the Typeset look does`() =
        assertScaleFrom(FILE_FACADE)

    private fun assertScaleFrom(firstClass: String) {
        val loader = FreshPackageLoader(checkNotNull(javaClass.classLoader))
        Class.forName(firstClass, true, loader)
        val facade = loader.loadClass(FILE_FACADE)
        val typography = Typography::class.java.cast(facade.getMethod("getSoftTypography").invoke(null))
        val type = loader.loadClass(TYPESET_TYPE)
        val fig = TextStyle::class.java.cast(type.getMethod("getFig").invoke(type.getField("INSTANCE").get(null)))
        assertEquals(fig.fontSize, typography.displayLarge.fontSize)
        assertEquals(fig.fontFamily, typography.displayLarge.fontFamily)
    }

    /** Defines this package's classes afresh, so their static initialisers run again; the rest is shared. */
    private class FreshPackageLoader(parent: ClassLoader) : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> =
            if (name.startsWith("$PACKAGE.")) {
                synchronized(getClassLoadingLock(name)) { findLoadedClass(name) ?: defineFresh(name) }
            } else {
                super.loadClass(name, resolve)
            }

        private fun defineFresh(name: String): Class<*> {
            val path = name.replace('.', '/') + ".class"
            val bytes = checkNotNull(parent.getResourceAsStream(path)) { path }.use { it.readBytes() }
            return defineClass(name, bytes, 0, bytes.size)
        }
    }

    private companion object {
        const val PACKAGE = "com.kevin.legion.ui.theme.soft"
        const val TYPESET_TYPE = "$PACKAGE.TypesetType"
        const val FILE_FACADE = "$PACKAGE.TypesetTypeKt"
    }
}
