package com.slukhayka.audiobooks.ui.components

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import androidx.appcompat.R as AppCompatR
import androidx.fragment.app.FragmentActivity
import com.slukhayka.audiobooks.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #2063 — the cast chooser/controller dialogs must inherit an opaque
 * AppCompat colorPrimary even when the Activity uses the production
 * Theme.MyApplication (platform DeviceDefault). Without it
 * MediaRouterThemeHelper throws "background can not be translucent: #0".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class CastDialogThemeTest {

    class ProductionThemeActivity : FragmentActivity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.Theme_MyApplication)
            super.onCreate(savedInstanceState)
        }
    }

    @Test
    fun `chooser dialog opens with an opaque cast primary`() {
        val dialog = CastDialogFactory().onCreateChooserDialogFragment()
            .onCreateChooserDialog(activity(), null)

        assertOpaquePrimary(dialog.context)
    }

    @Test
    fun `controller dialog opens with an opaque cast primary`() {
        val dialog = CastDialogFactory().onCreateControllerDialogFragment()
            .onCreateControllerDialog(activity(), null)

        assertOpaquePrimary(dialog.context)
    }

    private fun activity(): ProductionThemeActivity =
        Robolectric.buildActivity(ProductionThemeActivity::class.java).setup().get()

    private fun assertOpaquePrimary(context: Context) {
        val attributes = context.obtainStyledAttributes(intArrayOf(AppCompatR.attr.colorPrimary))
        val primary = try {
            attributes.getColor(0, Color.TRANSPARENT)
        } finally {
            attributes.recycle()
        }
        assertEquals("cast dialog colorPrimary must be opaque", 0xFF, Color.alpha(primary))
    }
}
