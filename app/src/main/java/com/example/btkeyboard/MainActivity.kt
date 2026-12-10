private fun setupHumanTyping() {
    etHumanText = findViewById(resources.getIdentifier("etHumanText", "id", packageName))
    tvTypingStatus = findViewById(resources.getIdentifier("tvTypingStatus", "id", packageName))
    btnStartHumanType = findViewById(resources.getIdentifier("btnStartHumanType", "id", packageName))
    btnPauseTyping = findViewById(resources.getIdentifier("btnPauseTyping", "id", packageName))
    btnStopTyping = findViewById(resources.getIdentifier("btnStopTyping", "id", packageName))

    btnStopTyping?.isEnabled = false
    btnPauseTyping?.isEnabled = false

    hid.typingProgressListener = object : HidController.TypingProgressListener {
        override fun onTypingProgress(sent: Int, total: Int, isRunning: Boolean, isPaused: Boolean) {
            val statusText = when {
                !isRunning -> "Idle ($sent/$total)"
                isPaused -> "Paused ($sent/$total)"
                else -> "Human typing... ($sent/$total)"
            }
            tvTypingStatus?.text = statusText
            btnStopTyping?.isEnabled = isRunning
            btnPauseTyping?.isEnabled = isRunning
        }

        override fun onTypingFinished(stoppedByUser: Boolean) {
            Toast.makeText(
                this@MainActivity,
                if (stoppedByUser) "Typing stopped" else "Typing finished",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    btnStartHumanType?.setOnClickListener {
        if (!hid.isConnected) {
            Toast.makeText(this, "Connect device first", Toast.LENGTH_SHORT).show()
            return@setOnClickListener
        }
        val textToType = etHumanText?.text?.toString().orEmpty()
        if (textToType.isEmpty()) {
            Toast.makeText(this, "Paste or type text first", Toast.LENGTH_SHORT).show()
            return@setOnClickListener
        }
        hid.startHumanTyping(
            text = textToType,
            extraModifiers = mods.current(),
            minDelayMs = 55L,
            maxDelayMs = 155L,
            typoChancePercent = 3,
            wordTypoChancePercent = 7
        )
    }

    btnPauseTyping?.setOnClickListener {
        hid.pauseOrResumeTyping()
    }

    btnStopTyping?.setOnClickListener {
        hid.stopTyping()
    }
}
