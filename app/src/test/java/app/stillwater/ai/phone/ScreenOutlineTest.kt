package app.stillwater.ai.phone

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenOutlineTest {
    private val login = ScreenSnapshot(
        "com.example.mail", "Mail", "Sign in",
        ScreenNode(
            className = "android.widget.FrameLayout",
            children = listOf(
                ScreenNode(className = "android.widget.TextView", text = "Welcome back", heading = true, bounds = ScreenBounds(0, 0, 100, 20)),
                ScreenNode(
                    className = "android.widget.EditText", text = "me@example.com", hint = "Email", editable = true, focusable = true,
                    viewId = "com.example.mail:id/email", bounds = ScreenBounds(0, 30, 100, 50),
                ),
                ScreenNode(className = "android.widget.EditText", text = "hunter2", hint = "Password", editable = true, password = true),
                ScreenNode(
                    className = "android.widget.EditText", text = "123456", editable = true,
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
                ),
                ScreenNode(className = "android.widget.EditText", text = "4111 1111", editable = true, viewId = "com.example:id/cardNumber"),
                ScreenNode(className = "android.view.View", text = "Account 0042", sensitive = true, contentDescription = "Account 0042"),
                ScreenNode(className = "android.widget.CheckBox", text = "Remember me", checkable = true, checked = true, clickable = true),
                ScreenNode(className = "android.widget.Button", text = "Sign in", clickable = true, bounds = ScreenBounds(0, 60, 100, 80)),
                ScreenNode(className = "android.widget.TextView", text = "Hidden promo", visible = false,
                    children = listOf(ScreenNode(text = "Also hidden"))),
                ScreenNode(className = "android.widget.LinearLayout"),
            ),
        ),
    )

    @Test fun `the outline names the app, marks the text as data and lists roles, flags, ids and bounds`() {
        val outline = ScreenOutline.build(login)
        val lines = outline.text.lines()
        assertEquals("Screen of Mail (com.example.mail)", lines[0])
        assertEquals(ScreenOutline.DATA_NOTE, lines[1])
        assertEquals("Window: Sign in", lines[2])
        assertEquals("[1] heading \"Welcome back\" @0,0,100,20", lines[3])
        assertEquals("[2] edit field \"me@example.com\" hint \"Email\" editable focusable #email @0,30,100,50", lines[4])
        assertTrue(outline.text.contains("checkbox \"Remember me\" checked clickable"))
        assertTrue(outline.text.contains("button \"Sign in\" clickable @0,60,100,80"))
        assertEquals(8, outline.listed)
        assertEquals(0, outline.omitted)
    }

    @Test fun `passwords, PINs, card numbers and sensitive nodes never appear`() {
        val text = ScreenOutline.build(login).text
        for (secret in listOf("hunter2", "123456", "4111", "Account 0042")) assertFalse(secret, text.contains(secret))
        assertTrue(text.contains("edit field ${ScreenOutline.PASSWORD_HIDDEN} hint \"Password\" editable"))
        assertTrue(text.contains(ScreenOutline.SENSITIVE_HIDDEN))
    }

    @Test fun `invisible nodes and their children, and empty containers, are left out`() {
        val text = ScreenOutline.build(login).text
        assertFalse(text.contains("Hidden promo"))
        assertFalse(text.contains("Also hidden"))
        assertFalse(text.contains("LinearLayout"))
    }

    @Test fun `password input types are recognised`() {
        assertTrue(ScreenOutline.passwordInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertTrue(ScreenOutline.passwordInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertTrue(ScreenOutline.passwordInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertFalse(ScreenOutline.passwordInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
        assertFalse(ScreenOutline.passwordInput(InputType.TYPE_CLASS_NUMBER))
    }

    @Test fun `sensitive names match whole words only`() {
        for (name in listOf("com.x:id/pin", "user_password", "otpField", "Card number", "CVV", "security code"))
            assertTrue(name, ScreenOutline.sensitiveName(name))
        for (name in listOf("com.x:id/spinner", "shipping_address", "pinned_notes", "Email", ""))
            assertFalse(name, ScreenOutline.sensitiveName(name))
    }

    @Test fun `truncation is deterministic and cuts at a node boundary`() {
        val many = ScreenSnapshot("com.example.list", null, null, ScreenNode(children = (1..500).map { ScreenNode(text = "Row $it", clickable = true) }))
        val first = ScreenOutline.build(many, maxChars = 2_000)
        assertEquals(first, ScreenOutline.build(many, maxChars = 2_000))
        assertTrue(first.text.length <= 2_000)
        assertEquals(500, first.listed + first.omitted)
        assertTrue(first.text.lines().last().startsWith("… ${first.omitted} more items not shown"))
        val capped = ScreenOutline.build(many, maxNodes = 10)
        assertEquals(10, capped.listed)
        assertTrue(capped.text.contains("[10] button \"Row 10\""))
        assertFalse(capped.text.contains("Row 11\""))
        assertEquals("Screen of com.example.list", first.text.lines().first())
    }

    @Test fun `long text is cut and quotes can't break a line`() {
        val node = ScreenNode(text = "a\"b\n" + "x".repeat(500))
        val line = ScreenOutline.describe(node)
        assertTrue(line.length < 200)
        assertFalse(line.contains('\n'))
        assertTrue(line.startsWith("text \"a'b x"))
    }

    @Test fun `roles come from the class and flags`() {
        assertEquals("switch", ScreenOutline.role(ScreenNode(className = "android.widget.Switch")))
        assertEquals("image button", ScreenOutline.role(ScreenNode(className = "android.widget.ImageView", clickable = true)))
        assertEquals("list", ScreenOutline.role(ScreenNode(className = "androidx.recyclerview.widget.RecyclerView")))
        assertEquals("button", ScreenOutline.role(ScreenNode(className = "android.view.View", clickable = true)))
        assertEquals("text", ScreenOutline.role(ScreenNode(className = "android.view.View")))
    }

    @Test fun `the denylist matches exact names and prefixes`() {
        assertEquals(PhoneDenylist.Category.PASSWORDS, PhoneDenylist.categoryOf("com.x8bit.bitwarden"))
        assertEquals(PhoneDenylist.Category.FINANCE, PhoneDenylist.categoryOf("com.paypal.android.p2pmobile"))
        assertEquals(PhoneDenylist.Category.AUTHENTICATOR, PhoneDenylist.categoryOf("com.google.android.apps.authenticator2"))
        assertEquals(null, PhoneDenylist.categoryOf("com.paypalish"))
        assertEquals(null, PhoneDenylist.categoryOf("com.android.chrome"))
    }
}
