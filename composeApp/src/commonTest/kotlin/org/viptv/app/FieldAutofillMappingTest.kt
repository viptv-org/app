package org.viptv.app

import org.viptv.app.components.*
import kotlin.test.*

class FieldAutofillMappingTest {
    @Test fun onlyAccountTokensReachThePasswordManager() {
        assertEquals(FieldAutofill.Username, fieldAutofill(autocompleteUsername))
        assertEquals(FieldAutofill.Username, fieldAutofill(autocompleteUsernamePasskey))
        assertEquals(FieldAutofill.Password, fieldAutofill(autocompleteCurrentPassword))
        assertEquals(FieldAutofill.NewPassword, fieldAutofill(autocompleteNewPassword))
        for (token in listOf("", "off", "email", "url", "name", "one-time-code"))
            assertEquals(FieldAutofill.Off, fieldAutofill(token), token)
    }
}
