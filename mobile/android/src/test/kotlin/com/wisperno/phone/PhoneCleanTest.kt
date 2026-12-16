package com.wisperno.phone

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class PhoneCleanTest {
    @Test fun umsAndStuttersGoAndTheSentenceIsPunctuated() {
        assertEquals("I think we should go with option A.", PhoneClean.clean("um i think we should uh go with with option A"))
        assertEquals("We should go now.", PhoneClean.clean("we should we should go now"))
        assertEquals("Can you send me the file?", PhoneClean.clean("can you, um, send me the file"))
        assertEquals("Do you know the answer?", PhoneClean.clean("do you know the answer"))
    }

    @Test fun scratchThatTakesBackWhatCameBefore() {
        assertEquals("Use the blue one.", PhoneClean.clean("use the red one. scratch that. use the blue one"))
        assertEquals("I need to scratch that itch.", PhoneClean.clean("I need to scratch that itch"))
    }

    @Test fun simpleStyles() {
        assertEquals("- One.\n- Two.", PhoneRules.apply("r:bullets", "One. Two."))
        assertEquals("hello there", PhoneRules.apply("r:lower", "Hello There."))
        assertEquals("I don't know, it's fine.", PhoneRules.apply("r:short", "I do not know, it is fine."))
        assertEquals("Do not worry, I am going to go.", PhoneRules.apply("r:full", "Don't worry, I'm gonna go."))
        assertEquals("We need it.", PhoneRules.apply("r:trim", "Basically we really just need it."))
        assertEquals("Left alone.", PhoneRules.apply("clean", "Left alone."))
    }
}
