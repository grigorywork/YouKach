package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test

class LayoutPolicyTest {
    @Test fun smallScreenKeepsLinkVisible() {
        val ui = layoutPolicy(320,615,1.3f,false,false)
        assertTrue(ui.compactIntro && ui.iconNavigation && ui.stackedSettings && !ui.scrollTabs)
        assertFalse(ui.showFooter)
        assertTrue(layoutPolicy(320,615,1.6f,false,false).scrollTabs)
    }
    @Test fun normalScreenShowsFullHeader() {
        val ui = layoutPolicy(360,800,1f,false,false)
        assertTrue(ui.showFooter)
        assertFalse(ui.compactIntro || ui.iconNavigation || ui.stackedSettings || ui.scrollTabs)
    }
    @Test fun progressLabelFitsBesideTheStandaloneLogo() {
        assertFalse(layoutPolicy(360,800,1f,true,false).iconNavigation)
        assertTrue(layoutPolicy(320,615,1.3f,true,false).iconNavigation)
        assertFalse(layoutPolicy(600,800,1f,true,false).iconNavigation)
    }
    @Test fun keyboardAndLandscapeKeepActionsAccessible() {
        val keyboard = layoutPolicy(390,850,1f,false,true)
        val landscape = layoutPolicy(800,360,1f,false,false)
        for (ui in listOf(keyboard,landscape)) {
            assertFalse(ui.showFooter)
            assertTrue(ui.compactIntro)
        }
    }
}
