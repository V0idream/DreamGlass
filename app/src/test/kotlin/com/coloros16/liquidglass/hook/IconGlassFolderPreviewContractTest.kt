package com.coloros16.liquidglass.hook

import android.graphics.Canvas
import java.util.ArrayList
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@Suppress("UNUSED_PARAMETER")
class IconGlassFolderPreviewContractTest {
    private class LegacyManager {
        fun drawParams(canvas: Canvas, page: Int, items: ArrayList<Any>, scale: Float, snapshot: Boolean?) = Unit
        fun drawParams(canvas: Canvas, items: ArrayList<Any>, scale: Float, snapshot: Boolean?) = Unit
    }

    private class OtaManager {
        fun drawParams(canvas: Canvas, items: ArrayList<Any>, snapshot: Boolean?) = Unit
        fun drawParams(canvas: Canvas, page: Int, items: ArrayList<Any>, snapshot: Boolean?) = Unit
    }

    @Test fun selectsLegacyScaledPage() {
        assertArrayEquals(
            arrayOf(Canvas::class.java, Integer.TYPE, ArrayList::class.java, java.lang.Float.TYPE, java.lang.Boolean::class.java),
            IconGlassFolderPreviewContract.pageEntry(LegacyManager::class.java).parameterTypes,
        )
    }

    @Test fun selectsOtaPageOverListOnlyDrawing() {
        assertArrayEquals(
            arrayOf(Canvas::class.java, Integer.TYPE, ArrayList::class.java, java.lang.Boolean::class.java),
            IconGlassFolderPreviewContract.pageEntry(OtaManager::class.java).parameterTypes,
        )
    }

    @Test fun recognizesListOnlyDrawingOnBothLaunchers() {
        val canvasList = arrayOf(Canvas::class.java, ArrayList::class.java)
        assertArrayEquals(
            canvasList + java.lang.Boolean::class.java,
            IconGlassFolderPreviewContract.listEntries(OtaManager::class.java).single().parameterTypes,
        )
        assertArrayEquals(
            canvasList + arrayOf(java.lang.Float.TYPE, java.lang.Boolean::class.java),
            IconGlassFolderPreviewContract.listEntries(LegacyManager::class.java).single().parameterTypes,
        )
    }

    @Test fun recognizesFolderChildrenBeforeTheirItemDataIsBound() {
        val oplusFolder = IconGlassPolicy.folderParent("com.android.launcher3.folder.OplusFolderPagedView")
        assertTrue(oplusFolder)
        assertTrue(IconGlassPolicy.folderParent("com.android.launcher3.folder.FolderPagedView"))
        assertFalse(IconGlassPolicy.folderParent("com.example.CustomFolderPagedView"))
        assertTrue(IconGlassPolicy.eligible(0, -1L, true, true, false, false, false, folderChild = oplusFolder))
        assertFalse(IconGlassPolicy.eligible(0, -1L, true, true, false, false, false))
        assertFalse(IconGlassPolicy.eligible(0, -1L, true, true, false, false, true, folderChild = oplusFolder))
    }
}
