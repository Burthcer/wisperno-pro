package com.wisperno.phone

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class SwearTest {
    @Test fun softenKeepsTheSentenceWhole() {
        assertEquals("What on earth do you not understand about my instructions?",
            Swear.apply("What the actual fuck do you not understand about my goddamn instructions?", "soften"))
        assertEquals("Shut up", Swear.apply("Shut the fuck up", "soften"))
        assertEquals("I don't care about it", Swear.apply("I don't give a shit about it", "soften"))
    }

    @Test fun anOldRemoveSettingBehavesAsSoften() {
        assertEquals(Swear.apply("what the fuck is this", "soften"), Swear.apply("what the fuck is this", "remove"))
    }

    @Test fun maskKeepsTheFirstLetter() = assertEquals("What the f***", Swear.apply("What the fuck", "mask"))

    @Test fun keepLeavesItAlone() = assertEquals("what the fuck", Swear.apply("what the fuck", "keep"))
}
