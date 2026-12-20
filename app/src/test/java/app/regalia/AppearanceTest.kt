package app.regalia

import app.regalia.data.*
import app.regalia.domain.json
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class AppearanceTest {
    @Test fun allBundledThemesAndCombinationsAreValid() {
        assertEquals("wave",initialLook.mode)
        assertEquals(11,presets.map { it.name }.toSet().size)
        for(p in presets) {
            assertEquals(p,json.decodeFromString<Look>(json.encodeToString(p)).checked())
            for(mode in listOf("wave","spotify","art")) {
                val look=p.style(mode).checked()
                assertEquals(mode,look.mode)
                assertTrue(look.visible("mini","play"))
                assertEquals(look,parseLook(json.encodeToString(look)))
            }
        }
    }

    @Test fun desktopJsonUsesOnlyPortableFields() {
        val theme=parseLook("""{"id":"night-flight","name":"Night Flight","font":"manrope",
            "accent":"#ff5500","background":"#07060b","css":"ignored","author":{"name":"Desktop"}}""")
        assertEquals("wave",theme.mode)
        assertTrue(theme.floating)
        assertEquals("#ff5500",theme.accent)
        assertEquals("#07060b",theme.background)
        assertEquals("manrope",theme.font)
        val light=parseLook("""{"name":"Custom","scheme":"white","font":"not-bundled","background":"#EEEEEF","accent":"#da1154"}""")
        assertEquals("light",light.scheme)
        assertEquals("inter",light.font)
        assertEquals("#151517",light.foreground)
    }

    @Test fun themeExchangeKeepsPersonalDataOnDevice() {
        val local=initialLook.copy(walls=listOf("drive","local-file"),customFont="private-font",font="custom",
            pins=listOf("playlist-a"),avatar="portrait",profile="Personal",home=sections.reversed(),
            zones=mapOf("timer" to 0),hidden=setOf("mini.next","home.recent","nav.library"),rotation=3)
        val raw=json.encodeToString(local.checked().portable())
        for (marker in listOf("local-file","private-font","playlist-a","portrait","Personal")) assertFalse(marker in raw)
        val imported=parseLook(raw).withLocalFiles(local)
        assertEquals(local.profile,imported.profile)
        assertEquals(local.pins,imported.pins)
        assertEquals("system",imported.font)
        assertEquals(listOf("drive"),imported.walls)
        assertEquals(0,imported.zone("timer"))
        assertEquals(sections.reversed(),imported.home)
        assertFalse(imported.visible("nav","library"))
    }

    @Test fun rejectMalformedFilesAndUnusableLayouts() {
        listOf(Look(accent="red"),Look(avatar="../file"),Look(walls=listOf("a/b")),
            Look(browse=listOf("genres","artists")),Look(hidden=setOf("browse.genres","browse.featured")),
            Look(font="https://invalid"),Look(scale=0),Look(textSize=1000),Look(blur=-1),
            Look(nav=listOf("home","home","search")),Look(home=emptyList()),Look(mini=emptyList()),
            Look(hidden=setOf("mini.play")),Look(hidden=setOf("nav.home")),Look(zones=mapOf("timer" to 9)),
            Look(hidden=stationOrder.map { "stations.$it" }.toSet()),
            Look(hidden=librarySections.map { "library.$it" }.toSet()),
            Look(hidden=sections.map { "home.$it" }.toSet())).forEach { invalid ->
                assertThrows(IllegalArgumentException::class.java) { parseLook(json.encodeToString(invalid)) }
            }
        assertThrows(IllegalArgumentException::class.java) { parseLook("""{"accent":"#ff5500"}""") }
    }
}
