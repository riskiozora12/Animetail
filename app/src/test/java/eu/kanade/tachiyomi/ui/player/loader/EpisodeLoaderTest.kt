package eu.kanade.tachiyomi.ui.player.loader

import eu.kanade.tachiyomi.animesource.model.Hoster
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EpisodeLoaderTest {

    private fun hoster(name: String, lazy: Boolean) = Hoster(hosterName = name, lazy = lazy)

    private fun List<Hoster>.lazyByName() = associate { it.hosterName to it.lazy }

    @Test
    fun `all lazy hosters are un-lazied so playback can start`() {
        val hosters = listOf(hoster("Voe", lazy = true), hoster("Byse", lazy = true))

        assertEquals(
            mapOf("Voe" to false, "Byse" to false),
            hosters.withDisabledLazy(HosterPriority("")).lazyByName(),
        )
    }

    @Test
    fun `all lazy keeps disabled hosters lazy`() {
        val hosters = listOf(hoster("Voe", lazy = true), hoster("Byse", lazy = true))

        assertEquals(
            mapOf("Voe" to false, "Byse" to true),
            hosters.withDisabledLazy(HosterPriority("", rawDisabled = "byse")).lazyByName(),
        )
    }

    @Test
    fun `disabled hosters become lazy when others can autoplay`() {
        val hosters = listOf(hoster("Voe", lazy = false), hoster("Byse", lazy = false))

        assertEquals(
            mapOf("Voe" to false, "Byse" to true),
            hosters.withDisabledLazy(HosterPriority("", rawDisabled = "Byse")).lazyByName(),
        )
    }

    @Test
    fun `lazy hosters stay lazy when an enabled hoster can autoplay`() {
        val hosters = listOf(hoster("Voe", lazy = false), hoster("Byse", lazy = true))

        assertEquals(
            mapOf("Voe" to false, "Byse" to true),
            hosters.withDisabledLazy(HosterPriority("")).lazyByName(),
        )
    }

    @Test
    fun `nothing autoplays when every hoster is disabled`() {
        val hosters = listOf(hoster("Voe", lazy = false), hoster("Byse", lazy = true))

        assertEquals(
            mapOf("Voe" to true, "Byse" to true),
            hosters.withDisabledLazy(HosterPriority("", rawDisabled = "Voe, Byse")).lazyByName(),
        )
    }

    @Test
    fun `empty list stays empty`() {
        assertEquals(emptyList<Hoster>(), emptyList<Hoster>().withDisabledLazy(HosterPriority("")))
    }
}
