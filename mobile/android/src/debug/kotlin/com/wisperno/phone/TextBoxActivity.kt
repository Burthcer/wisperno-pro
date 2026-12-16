package com.wisperno.phone

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.EditText

/** Debug builds only. `--ez bubble true` also shows the floating bubble. */
class TextBoxActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = EditText(this).apply {
            hint = "Test text box"
            contentDescription = "Test text box"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            gravity = Gravity.TOP
            setTextColor(Ui.PAPER)
            setHintTextColor(Ui.MUTED)
            val p = Ui.dp(this@TextBoxActivity, 20)
            setPadding(p, p * 3, p, p)
        }
        setContentView(box)
        box.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        if (intent.getBooleanExtra("bubble", false)) BubbleService.start(this)
    }
}
