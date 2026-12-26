package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test

class LayoutPolicyTest {
    @Test fun smallScreenKeepsLinkVisible() {
        val ui = layoutPolicy(320,615,1.3f,false,false)
        assertTrue(ui.compactIntro && ui.iconNavigation && ui.stackedSettings)
        assertTrue(layoutPolicy(320,615,1.6f,false,false).stackedSettings)
    }
    @Test fun normalScreenShowsFullHeader() {
        val ui = layoutPolicy(360,800,1f,false,false)
        assertFalse(ui.compactIntro || ui.iconNavigation || ui.stackedSettings)
    }
    @Test fun progressLabelFitsBesideSettings() {
        assertFalse(layoutPolicy(360,800,1f,true,false).iconNavigation)
        assertTrue(layoutPolicy(320,615,1.3f,true,false).iconNavigation)
        assertFalse(layoutPolicy(600,800,1f,true,false).iconNavigation)
    }
    @Test fun keyboardAndLandscapeKeepActionsAccessible() {
        val keyboard = layoutPolicy(390,850,1f,false,true)
        val landscape = layoutPolicy(800,360,1f,false,false)
        for (ui in listOf(keyboard,landscape)) {
            assertTrue(ui.compactIntro)
        }
    }
}
