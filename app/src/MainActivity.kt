package com.androidgithubtransfer

import android.app.Activity
import android.os.Bundle
import android.content.Intent
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import org.apache.commons.compress.compressors.CompressorStreamFactory
import org.apache.commons.compress.archivers.ArchiveStreamFactory
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.CompressorException
import org.apache.commons.compress.archivers.ArchiveException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import com.github.junrar.Archive as JunrarArchive

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var token: EditText
    private lateinit var tokenKind: Spinner
    private lateinit var noteField: EditText
    private lateinit var owner: EditText
    private lateinit var repo: EditText
    private lateinit var branch: EditText
    private lateinit var tree: LinearLayout
    private lateinit var editor: EditText
    private lateinit var status: TextView
    private lateinit var reportIndicator: TextView
    private var greenBuildExportState: String = "neutral"
    private lateinit var greenBuildButton: Button
    private var reportResultState: String = "neutral"
    private lateinit var pathLabel: TextView
    private var currentPath = ""
    private var currentSha: String? = null
    private var currentFile: String? = null
    private var treeData = JSONArray()
    private val childrenByFolder = mutableMapOf<String, MutableList<JSONObject>>()
    private var fullscreen = false
    private var activeToken = ""
    private var replaceOnImport = false
    private lateinit var subTree: LinearLayout
    private var selectedManagerFolder = ""
    private var restoringState = false
    private var transferClipboard = emptyList<String>()
    private var transferClipboardMove = false
    private var transferClipboardRepository = ""
    private var transferClipboardBranch = ""
    private var commitHistoryCache = JSONArray()
    private var pendingCommitExportMode = ""
    private var pendingCommitSelections = emptyList<JSONObject>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        buildUi()
        loadBookmarks()
        restoreSession()
    }

    private val tokenKeyAlias = "AndroidGitHubTransfer.TokenKey.v1"

    private fun getOrCreateTokenKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(tokenKeyAlias, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                tokenKeyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun encryptToken(plainText: String): String {
        if (plainText.isEmpty()) return ""
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateTokenKey())
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val payload = cipher.iv + encrypted
        return android.util.Base64.encodeToString(payload, android.util.Base64.NO_WRAP)
    }

    private fun decryptToken(encoded: String): String {
        if (encoded.isEmpty()) return ""
        val payload = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
        require(payload.size > 12) { "Encrypted token data is incomplete" }
        val iv = payload.copyOfRange(0, 12)
        val encrypted = payload.copyOfRange(12, payload.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateTokenKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    private fun saveSession() {
        val prefs = getSharedPreferences("github_session", MODE_PRIVATE)
        val edit = prefs.edit()
        try {
            edit.putString("token_encrypted", encryptToken(token.text.toString()))
            edit.remove("token")
        } catch (e: Exception) {
            // Never fall back to writing the credential in plaintext.
            edit.remove("token")
            edit.remove("token_encrypted")
            runOnUiThread {
                Toast.makeText(this, "Token could not be saved securely. Keep it copied before leaving.", Toast.LENGTH_LONG).show()
            }
        }
        edit.putInt("tokenKind", tokenKind.selectedItemPosition)
            .putString("tokenNote", noteField.text.toString())
            .putString("owner", owner.text.toString())
            .putString("repo", repo.text.toString())
            .putString("branch", branch.text.toString())
            .apply()
    }

    private fun restoreSession() {
        val prefs = getSharedPreferences("github_session", MODE_PRIVATE)
        restoringState = true
        val encrypted = prefs.getString("token_encrypted", null)
        val legacyPlain = prefs.getString("token", null)
        val restoredToken = try {
            when {
                encrypted != null -> decryptToken(encrypted)
                legacyPlain != null -> legacyPlain
                else -> ""
            }
        } catch (e: Exception) {
            ""
        }
        token.setText(restoredToken)
        // Migrate older plaintext sessions to Android Keystore-backed encryption.
        if (encrypted == null && legacyPlain != null) {
            try {
                prefs.edit().putString("token_encrypted", encryptToken(legacyPlain)).remove("token").apply()
            } catch (_: Exception) {
                prefs.edit().remove("token").remove("token_encrypted").apply()
            }
        }
        tokenKind.setSelection(prefs.getInt("tokenKind", 0).coerceIn(0, 1))
        noteField.setText(prefs.getString("tokenNote", ""))
        owner.setText(prefs.getString("owner", ""))
        repo.setText(prefs.getString("repo", ""))
        branch.setText(prefs.getString("branch", "main"))
        activeToken = token.text.toString().trim()
        restoringState = false
        if (encrypted != null && restoredToken.isEmpty()) {
            Toast.makeText(this, "Saved token could not be decrypted. Please enter it again.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onPause() {
        if (::token.isInitialized) saveSession()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        // Keep the saved credential/session available when returning from background.
        if (::token.isInitialized && !restoringState && token.text.isNullOrBlank().not()) {
            activeToken = token.text.toString().trim()
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        // System Back backgrounds the app instead of closing it. Use the top-right X to exit.
        moveTaskToBack(true)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun button(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = if (label.length > 15) 10f else 12f
            setTextColor(if (label.contains("Delete", ignoreCase = true)) Color.YELLOW else Color.rgb(25, 38, 82))
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                if (label.contains("Delete", ignoreCase = true)) Color.RED else Color.rgb(220, 226, 238)
            ))
            minWidth = 0
            minHeight = 0
            setPadding(dp(3), 0, dp(3), 0)
            layoutParams = LinearLayout.LayoutParams(dp(100), dp(53)).apply {
                gravity = Gravity.CENTER_VERTICAL
                setMargins(dp(2), dp(2), dp(2), dp(2))
            }
            setOnClickListener { action() }
        }
    private fun horizontalButtonStrip(parent: LinearLayout): LinearLayout {
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = true
            layoutParams = LinearLayout.LayoutParams(-1, dp(57))
        }
        val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        scroll.addView(strip)
        parent.addView(scroll)
        return strip
    }
    private fun row(parent: LinearLayout): LinearLayout = LinearLayout(this).also {
        it.orientation = LinearLayout.HORIZONTAL
        it.gravity = Gravity.CENTER_VERTICAL
        parent.addView(it, LinearLayout.LayoutParams(-1, -2))
    }
    private fun field(hint: String, width: Float = 0f): EditText = EditText(this).apply {
        this.hint = hint; textSize = 13f; isSingleLine = true
        if (width > 0f) layoutParams = LinearLayout.LayoutParams(0, dp(48), width)
    }
    private fun buildUi() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(6), dp(4), dp(6), dp(4))
            setBackgroundColor(Color.rgb(238, 241, 245))
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topBar.addView(TextView(this).apply {
            text = "AndroidGitHubTransfer"
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.rgb(25, 38, 82))
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f)
            gravity = Gravity.CENTER_VERTICAL
        })
        topBar.addView(Button(this).apply {
            text = "✕"
            textSize = 22f
            setTextColor(Color.WHITE)
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(190, 45, 45)))
            minWidth = dp(48); minHeight = dp(42)
            setOnClickListener {
                saveSession()
                finish()
            }
        })
        page.addView(topBar)

        mainScroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mainScroll.addView(content)
        page.addView(mainScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        editorPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(8))
        }
        status = TextView(this).apply {
            text = "Ready • AndroidGitHubTransfer"
            textSize = 12f
            setTextColor(Color.DKGRAY)
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }
        reportIndicator = TextView(this).apply {
            text = "●"
            textSize = 23f
            gravity = Gravity.CENTER
            setTextColor(Color.GRAY)
            contentDescription = "No completed operation yet"
            setPadding(dp(8), 0, dp(8), 0)
        }
        val reportBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), 0)
            addView(status, LinearLayout.LayoutParams(0, -2, 1f))
            addView(reportIndicator, LinearLayout.LayoutParams(dp(42), dp(42)))
        }
        page.addView(reportBar)
        setContentView(page)

        val authTitle = TextView(this).apply { text = "GitHub connection"; textStyleBold(); textSize = 16f }
        content.addView(authTitle)
        tokenKind = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Fine-grained personal access token", "Classic personal access token"))
        }
        content.addView(tokenKind)
        val createTokenRow = row(content)
        createTokenRow.addView(button("Create Classic Token") { openTokenCreationPage(classic = true) })
        noteField = field("Note", 1f)
        createTokenRow.addView(noteField)
        val fineTokenRow = row(content)
        fineTokenRow.addView(button("Create Fine-grained Token") { openTokenCreationPage(classic = false) })
        token = field("Paste GitHub token")
        token.inputType = 129
        content.addView(token, LinearLayout.LayoutParams(-1, dp(48)))
        val authRow = row(content)
        authRow.addView(button("Connect / Verify") { verifyToken() })
        authRow.addView(button("Clear Token") { token.text.clear(); activeToken = ""; status("Token cleared from the app session") })

        val repoRow = row(content)
        owner = field("Owner (optional for sign-in)", 1f); repo = field("Repository (optional for sign-in)", 1f); branch = field("Branch (default: main)", 1f).apply { setText("main") }
        repoRow.addView(owner); repoRow.addView(repo); repoRow.addView(branch)
        // Keep the account-wide repository list directly visible, separate from the
        // horizontally scrolling project-action strip.
        val allReposRow = row(content)
        fun repositoryActionParams() = LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            setMargins(dp(2), dp(3), dp(2), dp(5))
        }
        allReposRow.addView(button("NEW REPOSITORY") { createRepositoryDialog() }.apply {
            layoutParams = repositoryActionParams()
        })
        allReposToggle = button("ALL REPOSITORIES  ▼") { toggleAllRepositories() }.apply {
            layoutParams = repositoryActionParams()
        }
        allReposRow.addView(allReposToggle)
        allReposRow.addView(button("SEARCH REPOSITORIES") { showRepositorySearchDialog() }.apply {
            layoutParams = repositoryActionParams()
        })
        allRepositoriesPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setBackgroundColor(Color.rgb(247, 249, 252))
            setPadding(dp(5), dp(5), dp(5), dp(5))
        }
        val sortRow = row(allRepositoriesPanel)
        repositorySortSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Date", "Work type (topics)", "Output type (language)", "Name", "Size"))
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    repositorySortKey = listOf("Date", "Work type (topics)", "Output type (language)", "Name", "Size").getOrElse(position) { "Date" }
                    if (cachedRepositories.length() > 0) renderAllRepositoriesPanel()
                }
            }
        }
        repositorySortDirection = button("DESCENDING") {
            repositorySortDescending = !repositorySortDescending
            repositorySortDirection.text = if (repositorySortDescending) "DESCENDING" else "ASCENDING"
            if (cachedRepositories.length() > 0) renderAllRepositoriesPanel()
        }.apply { layoutParams = LinearLayout.LayoutParams(dp(145), dp(48)) }
        sortRow.addView(repositorySortSpinner)
        sortRow.addView(repositorySortDirection)
        val allRepoActions = horizontalButtonStrip(allRepositoriesPanel)
        allRepoActions.addView(button("REFRESH LIST") { loadAllRepositoriesIntoPanel() })
        allRepoActions.addView(button("SHOW BOOKMARKS") {
            showBookmarksOnly = true
            loadAllRepositoriesIntoPanel()
        })
        allRepoActions.addView(button("SHOW ALL") {
            showBookmarksOnly = false
            loadAllRepositoriesIntoPanel()
        })
        allRepoActions.addView(button("SAVE LIST TXT") { saveAllRepositoriesAsTxt() })
        allRepoActions.addView(button("SELECT ALL") {
            for (i in 0 until allRepositoriesList.childCount) {
                val card = allRepositoriesList.getChildAt(i) as? LinearLayout ?: continue
                val title = card.getChildAt(0) as? LinearLayout ?: continue
                (0 until title.childCount).mapNotNull { title.getChildAt(it) as? CheckBox }.firstOrNull()?.isChecked = true
            }
        })
        allRepoActions.addView(button("CLEAR") {
            for (i in 0 until allRepositoriesList.childCount) {
                val card = allRepositoriesList.getChildAt(i) as? LinearLayout ?: continue
                val title = card.getChildAt(0) as? LinearLayout ?: continue
                (0 until title.childCount).mapNotNull { title.getChildAt(it) as? CheckBox }.firstOrNull()?.isChecked = false
            }
        })
        allRepositoriesList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        allRepositoriesPanel.addView(allRepositoriesList)
        content.addView(allRepositoriesPanel)
        // Fixed leading action order: replace, successful-build export, current-project download.
        val actions = horizontalButtonStrip(content)
        actions.addView(button("REPLACE THIS PROJECT") { replaceProject() }.apply {
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(255, 244, 190)))
            setTextColor(Color.rgb(55, 48, 25))
        })
        greenBuildButton = button("EXPORT GREEN BUILDS ●") { exportGreenBuildProjects() }.apply {
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(225, 225, 225)))
            setTextColor(Color.DKGRAY)
            contentDescription = "Export repositories whose latest GitHub Actions build succeeded"
        }
        actions.addView(greenBuildButton)
        actions.addView(button("DOWNLOAD THIS PROJECT") { exportProject() })
        actions.addView(button("COMMIT HISTORY") { showCommitHistory() })
        actions.addView(button("COMMIT") { commitChanges() }.apply {
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(76, 175, 80)))
            setTextColor(Color.WHITE)
        })
        actions.addView(button("DELETE SELECTED") { deleteSelectedRepositoriesFromPanel() }.apply {
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.RED))
            setTextColor(Color.YELLOW)
        })
        actions.addView(button("Import Project") { importProject() })
        actions.addView(button("Import Files") { chooseImportFiles() })
        actions.addView(button("Import Folder") { chooseImportFolder() })
        actions.addView(button("Share") { shareRepositoryContent() })
        actions.addView(button("Delete Repository") { deleteProject() })
        actions.addView(button("Copy") { stageTransfer(false) })
        actions.addView(button("Move") { stageTransfer(true) })
        actions.addView(button("Paste") { pasteItem() })
        actions.addView(button("Add File") { addFile() })
        actions.addView(button("Add Folder") { addFolder() })

        val repoHeader = row(content)
        val repoTitle = TextView(this).apply {
            text = "Repository manager • tap folder to open"
            textStyleBold()
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        repoHeader.addView(repoTitle)
        repoHeader.addView(button("Save List TXT") { saveRepositoryListAsTxt() })
        val managerSplit = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2)
            setBackgroundColor(Color.WHITE)
        }
        val treeScroll = ScrollView(this).apply {
            setBackgroundColor(Color.WHITE)
            isFillViewport = false
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        tree = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(5), dp(5), dp(5), dp(5)) }
        treeScroll.addView(tree)
        val subScroll = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(247, 249, 252))
            isFillViewport = false
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        subTree = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(5), dp(5), dp(5), dp(5)) }
        subScroll.addView(subTree)
        managerSplit.addView(treeScroll)
        managerSplit.addView(View(this).apply { setBackgroundColor(Color.LTGRAY) }, LinearLayout.LayoutParams(dp(1), -1))
        managerSplit.addView(subScroll)
        content.addView(managerSplit)
        val treeActions = row(content)
        treeActions.addView(button("Refresh") { loadTree() })
        treeActions.addView(button("Up") { currentPath = currentPath.substringBeforeLast('/', ""); loadTree() })
        treeActions.addView(button("Open Repository") { currentPath = ""; loadTree() })

        val editTitle = TextView(this).apply { text = "Text editor"; textStyleBold(); textSize = 15f }
        editorPanel.addView(editTitle)
        pathLabel = TextView(this).apply { text = "No file selected"; textSize = 12f; setTextColor(Color.DKGRAY) }
        editorPanel.addView(pathLabel)
        editorTools = row(editorPanel)
        val toolsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = true
            layoutParams = LinearLayout.LayoutParams(0, dp(57), 1f)
        }
        val tools = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        toolsScroll.addView(tools)
        editorTools.addView(toolsScroll)
        tools.addView(button("Find") { findText() })
        tools.addView(button("Replace All") { replaceAll() }.apply {
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(255, 244, 190)))
            setTextColor(Color.rgb(55, 48, 25))
        })
        tools.addView(button("Select All") {
            editor.requestFocus()
            editor.post {
                val length = editor.text?.length ?: 0
                editor.setSelection(0, length)
                status("Selected all $length characters in the editor")
            }
        })
        tools.addView(button("Delete Selected") { deleteGeneralSelection() })
        tools.addView(button("Full Screen") { toggleFullscreen(content) })
        val arrows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(104), dp(57))
        }
        val arrowTop = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val arrowBottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        addRepeatArrow(arrowTop, "↑") { moveCursor(-1, 0) }
        addRepeatArrow(arrowTop, "↓") { moveCursor(1, 0) }
        addRepeatArrow(arrowBottom, "←") { moveCursor(0, -1) }
        addRepeatArrow(arrowBottom, "→") { moveCursor(0, 1) }
        arrows.addView(arrowTop); arrows.addView(arrowBottom)
        editorTools.addView(arrows)
        editor = EditText(this).apply {
            setTextColor(Color.BLACK); setHintTextColor(Color.GRAY); setHint("Open a text file to view or edit")
            setBackgroundColor(Color.WHITE); gravity = Gravity.TOP or Gravity.START
            typeface = Typeface.MONOSPACE; textSize = 14f; minLines = 12
            setPadding(dp(10), dp(10), dp(10), dp(10))
            isFocusable = true
            isFocusableInTouchMode = true
            setTextIsSelectable(false)
        }
        val editorScroll = ScrollView(this).apply {
            tag = "editorTextScroll"
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            isSmoothScrollingEnabled = true
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            setBackgroundColor(Color.WHITE)
        }
        editorScroll.addView(editor, ViewGroup.LayoutParams(-1, -2))
        editorPanel.addView(editorScroll, LinearLayout.LayoutParams(-1, dp(340)))
        content.addView(editorPanel, LinearLayout.LayoutParams(-1, -2))
        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { colorize() }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun TextView.textStyleBold() { setTypeface(typeface, Typeface.BOLD) }
    private fun updateReportIndicator(state: String, description: String) {
        if (reportResultState == state) return
        reportResultState = state
        val color = when (state) {
            "success" -> Color.rgb(34, 170, 75)
            "failure" -> Color.rgb(220, 45, 45)
            else -> Color.GRAY
        }
        reportIndicator.setTextColor(color)
        reportIndicator.contentDescription = description
        reportIndicator.clearAnimation()
        if (state == "success" || state == "failure") {
            val blink = android.view.animation.AlphaAnimation(1.0f, 0.25f).apply {
                duration = 650
                repeatMode = android.view.animation.Animation.REVERSE
                repeatCount = android.view.animation.Animation.INFINITE
            }
            reportIndicator.startAnimation(blink)
        }
    }

    private fun status(s: String) {
        runOnUiThread {
            val isFailure = s.startsWith("Error:", ignoreCase = true)
            val normalized = s.lowercase(java.util.Locale.ROOT)
            val isCompletion = !isFailure && listOf(
                "complete", "completed", "success", "successful", "created",
                "deleted", "saved", "committed", "imported", "exported",
                "moved", "updated", "connected", "verified", "added"
            ).any { normalized.contains(it) }
            if (isFailure) updateReportIndicator("failure", "Last operation failed")
            else if (isCompletion) updateReportIndicator("success", "Last operation succeeded")

            if (isFailure) {
                status.text = "Ready • AndroidGitHubTransfer"
                val detail = s.removePrefix("Error:").trim()
                val message = if (detail.contains("HTTP 401", ignoreCase = true) ||
                    detail.contains("Bad credentials", ignoreCase = true)) {
                    "GitHub rejected the supplied token (HTTP 401 — Bad credentials).\\n\\n" +
                    "Check that the token was copied completely, has not expired or been revoked, " +
                    "and that the selected token type matches the token you created. " +
                    "Then enter it again and tap Connect / Verify.\\n\\n" + detail
                } else detail
                android.app.AlertDialog.Builder(this)
                    .setTitle("Operation error")
                    .setMessage(message)
                    .setPositiveButton("OK", null)
                    .show()
            } else {
                status.text = s
            }
        }
    }
    // 404 is accepted only for the specific lookup where a missing file is expected.
    // All other HTTP failures, including missing repositories/branches, are surfaced.
    private fun requestArray(method: String, path: String): JSONArray {
        val conn = (URL("https://api.github.com$path").openConnection() as HttpURLConnection)
        try {
            conn.requestMethod = method
            conn.connectTimeout = 20000
            conn.readTimeout = 30000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            conn.setRequestProperty("Authorization", "Bearer $activeToken")
            conn.setRequestProperty("User-Agent", "AndroidGitHubTransfer")
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val detail = try { JSONObject(response).optString("message", response) } catch (_: Exception) { response }
                throw Exception("GitHub API error ($code): $detail")
            }
            return JSONArray(response)
        } finally {
            conn.disconnect()
        }
    }

    private fun request(method: String, path: String, body: JSONObject? = null, allowNotFound: Boolean = false): JSONObject {
        val conn = (URL("https://api.github.com$path").openConnection() as HttpURLConnection)
        try {
            conn.requestMethod = method
            conn.connectTimeout = 20000
            conn.readTimeout = 30000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            conn.setRequestProperty("Authorization", "Bearer $activeToken")
            conn.setRequestProperty("User-Agent", "AndroidGitHubTransfer")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            if (allowNotFound && code == 404) {
                conn.errorStream?.close()
                return JSONObject()
            }
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val detail = try { JSONObject(response).optString("message", response) } catch (_: Exception) { response }
                val accepted = conn.getHeaderField("X-Accepted-GitHub-Permissions")
                val permissionHint = if (accepted.isNullOrBlank()) "" else " • Required permission: $accepted"
                val guidance = when {
                    detail.contains("sha", ignoreCase = true) ->
                        " • The target file already exists but GitHub did not accept a current SHA. Refresh the repository, reopen the file, and retry; this version also fetches SHA before writes."
                    accepted?.contains("workflows", ignoreCase = true) == true || path.contains(".github/workflows") ->
                        " • This operation touches a workflow file. Fine-grained token needs Contents: Read and write AND Workflows: Read and write for this repository."
                    code == 403 && method == "DELETE" && path.matches(Regex("/repos/[^/]+/[^/]+")) ->
                        " • Deleting an entire repository requires Fine-grained token permission Administration: Read and write, and the account must have permission to delete this repository. Contents: Read and write is not sufficient."
                    code == 403 ->
                        " • Check that this token has write access to the selected repository."
                    else -> ""
                }
                throw Exception("GitHub HTTP $code: ${detail.ifBlank { "No error details returned" }}$permissionHint$guidance")
            }
            return if (response.isBlank()) JSONObject() else JSONObject(response)
        } finally {
            conn.disconnect()
        }
    }
    private fun requireRepositoryFields() {
        if (owner.text.toString().trim().isBlank()) throw Exception("Enter the GitHub owner (account or organization) to use repository features")
        if (repo.text.toString().trim().isBlank()) throw Exception("Enter the repository name to use repository features")
    }
    private fun baseRepo(): String {
        requireRepositoryFields()
        return "/repos/${enc(owner.text.toString().trim())}/${enc(repo.text.toString().trim())}"
    }
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun openTokenCreationPage(classic: Boolean) {
        val note = noteField.text.toString().trim()
        if (note.isBlank()) {
            status("Enter a Note first. GitHub will receive this text in the token Note/description field.")
            noteField.requestFocus()
            return
        }
        val encodedNote = URLEncoder.encode(note, "UTF-8")
        val tokenUrl = if (classic) {
            "https://github.com/settings/tokens/new?description=$encodedNote&scopes=repo,delete_repo,workflow"
        } else {
            val encodedName = URLEncoder.encode("AndroidGitHubTransfer", "UTF-8")
            "https://github.com/settings/personal-access-tokens/new" +
                "?name=$encodedName&description=$encodedNote" +
                "&contents=write&workflows=write&administration=write"
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(tokenUrl)))
            status(if (classic)
                "GitHub Classic token page opened. Check the Note and selected scopes before generating."
            else
                "GitHub Fine-grained token page opened. Review repository access and permissions before generating.")
        } catch (e: Exception) {
            status("Could not open GitHub token page: ${e.message}")
        }
    }

    private fun verifyToken() {
        activeToken = token.text.toString().trim()
        if (activeToken.isBlank()) { status("Enter a GitHub token first"); return }
        runTask("Verifying GitHub account token…") {
            // Account authentication is independent from repository selection.
            // GET /user validates the token for both classic and fine-grained PATs.
            val user = request("GET", "/user")
            val login = user.optString("login", "authenticated account")
            val ownerName = owner.text.toString().trim()
            val repoName = repo.text.toString().trim()
            if (ownerName.isNotBlank() && repoName.isNotBlank()) {
                val repository = request("GET", baseRepo())
                val fullName = repository.optString("full_name", "$ownerName/$repoName")
                status("GitHub authenticated: $login • Repository access confirmed: $fullName")
                currentPath = ""
                loadTree()
            } else {
                status("GitHub authenticated: $login • Token is valid. Enter Owner and Repository only when you want to manage a repository.")
            }
        }
    }
    private fun loadTree() = runTask("Loading repository tree…") {
        requireRepositoryFields()
        val b = branch.text.toString().trim().ifBlank { "main" }
        val ref = request("GET", "${baseRepo()}/git/ref/heads/${enc(b)}")
        val sha = ref.getJSONObject("object").getString("sha")
        val data = request("GET", "${baseRepo()}/git/trees/$sha?recursive=1")
        treeData = data.optJSONArray("tree") ?: JSONArray()
        buildTreeIndex()
        drawTree()
    }
    private val CREATE_REPOSITORY_LIST_TXT = 4107
    private val CREATE_ALL_REPOSITORIES_TXT = 4108

    // Export the complete loaded GitHub repository tree as a UTF-8 plain-text file.
    private fun saveRepositoryListAsTxt() {
        if (treeData.length() == 0) {
            status("Load a GitHub repository before saving its list")
            return
        }
        val repoName = repo.text.toString().trim().ifBlank { "Repository" }
        val create = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "$repoName-list.txt")
        }
        try {
            startActivityForResult(create, CREATE_REPOSITORY_LIST_TXT)
            status("Choose where to save the repository list (.txt)…")
        } catch (e: Exception) {
            status("Cannot open save dialog: ${e.message}")
        }
    }

    private fun writeRepositoryListTxt(uri: android.net.Uri) {
        runTask("Saving repository list…") {
            val ownerName = owner.text.toString().trim()
            val repoName = repo.text.toString().trim()
            val branchName = branch.text.toString().trim()
            val textContent = buildString {
                appendLine("GitHub Repository List")
                appendLine("Repository: $ownerName/$repoName")
                appendLine("Branch: $branchName")
                appendLine("Generated by AndroidGitHubTransfer")
                appendLine()
                appendLine("TYPE\\tPATH")
                for (i in 0 until treeData.length()) {
                    val item = treeData.getJSONObject(i)
                    val type = if (item.optString("type") == "tree") "FOLDER" else "FILE"
                    appendLine("$type\\t${item.optString("path")}")
                }
            }
            contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(textContent)
            } ?: throw Exception("Could not open the selected text file")
            status("Repository list saved as TXT (${treeData.length()} entries)")
        }
    }

    private fun buildTreeIndex() {
        childrenByFolder.clear()
        for (i in 0 until treeData.length()) {
            val item = treeData.optJSONObject(i) ?: continue
            val path = item.optString("path")
            if (path.isBlank()) continue
            val parent = path.substringBeforeLast('/', "")
            childrenByFolder.getOrPut(parent) { mutableListOf() }.add(item)
        }
        childrenByFolder.values.forEach { items -> items.sortBy { it.optString("path").substringAfterLast('/') .lowercase() } }
    }

    private fun drawTree() {
        runOnUiThread {
            tree.removeAllViews()
            subTree.removeAllViews()
            val children = childrenByFolder[currentPath].orEmpty()
            val dirs = children.filter { it.optString("type") == "tree" }
            val files = children.filter { it.optString("type") == "blob" }
            tree.addView(TextView(this).apply {
                text = "MAIN • ${if (currentPath.isBlank()) "Repository root" else currentPath}"
                textSize = 12f; setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.rgb(35, 70, 125))
            })
            dirs.forEach { item ->
                val full = item.optString("path")
                val dir = full.substringAfterLast('/')
                val itemRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                val check = CheckBox(this).apply {
                    minWidth = dp(48); minHeight = dp(48)
                    buttonTintList = android.content.res.ColorStateList.valueOf(Color.rgb(40, 100, 180))
                    scaleX = 1.25f; scaleY = 1.25f
                    isChecked = selectedPaths.contains(full) || selectedPaths.any { it.startsWith("$full/") }
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) {
                            selectedPaths.add(full)
                            for (i in 0 until treeData.length()) {
                                val childPath = treeData.optJSONObject(i)?.optString("path") ?: continue
                                if (childPath.startsWith("$full/")) selectedPaths.add(childPath)
                            }
                        } else selectedPaths.removeAll { it == full || it.startsWith("$full/") }
                    }
                }
                val icon = TextView(this).apply {
                    text = "📁"; textSize = 45f; gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(58), dp(60))
                }
                val label = TextView(this).apply {
                    text = dir; textSize = 13f; setTextColor(Color.rgb(30, 45, 70))
                    setPadding(dp(3), dp(8), dp(4), dp(8))
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    setOnClickListener { selectedManagerFolder = full; currentPath = full; drawTree() }
                    setOnLongClickListener { selectedPath = full; selectedPaths.add(full); status("Selected folder: $full"); true }
                }
                itemRow.addView(check); itemRow.addView(icon); itemRow.addView(label); tree.addView(itemRow)
            }
            files.forEach { item ->
                val path = item.optString("path")
                val itemRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                val check = CheckBox(this).apply {
                    minWidth = dp(48); minHeight = dp(48)
                    buttonTintList = android.content.res.ColorStateList.valueOf(Color.rgb(40, 100, 180))
                    scaleX = 1.25f; scaleY = 1.25f
                    isChecked = selectedPaths.contains(path)
                    setOnCheckedChangeListener { _, checked -> if (checked) selectedPaths.add(path) else selectedPaths.remove(path) }
                }
                val icon = TextView(this).apply {
                    text = "📄"; textSize = 45f; gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(58), dp(60))
                }
                val label = TextView(this).apply {
                    text = path.substringAfterLast('/'); textSize = 12f
                    setTextColor(Color.rgb(30, 45, 70)); setPadding(dp(3), dp(7), dp(4), dp(7))
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    setOnClickListener { openFile(path) }
                    setOnLongClickListener { selectedPath = path; selectedPaths.add(path); status("Selected: $path"); true }
                }
                itemRow.addView(check); itemRow.addView(icon); itemRow.addView(label); tree.addView(itemRow)
            }
            if (dirs.isEmpty() && files.isEmpty()) tree.addView(TextView(this).apply { text = "Empty folder"; setPadding(8,8,8,8) })

            subTree.addView(TextView(this).apply {
                text = "SUBFOLDERS • ${selectedManagerFolder.ifBlank { "select a folder" }}"
                textSize = 12f; setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.rgb(35, 100, 65))
            })
            if (selectedManagerFolder.isNotBlank()) {
                childrenByFolder[selectedManagerFolder].orEmpty().forEach { item ->
                    val path = item.optString("path")
                    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    val check = CheckBox(this).apply {
                        minWidth = dp(48); minHeight = dp(48)
                        buttonTintList = android.content.res.ColorStateList.valueOf(Color.rgb(40, 100, 180))
                        scaleX = 1.25f; scaleY = 1.25f
                        isChecked = selectedPaths.contains(path)
                        setOnCheckedChangeListener { _, checked -> if (checked) selectedPaths.add(path) else selectedPaths.remove(path) }
                    }
                    val icon = TextView(this).apply {
                        text = if (item.optString("type") == "tree") "📁" else "📄"
                        textSize = 45f; gravity = Gravity.CENTER
                        layoutParams = LinearLayout.LayoutParams(dp(58), dp(60))
                    }
                    val name = TextView(this).apply {
                        text = path.substringAfterLast('/'); textSize = 12f; setTextColor(Color.rgb(30, 45, 70))
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                        setOnClickListener {
                            if (item.optString("type") == "tree") { currentPath = path; selectedManagerFolder = path; drawTree() }
                            else openFile(path)
                        }
                    }
                    row.addView(check); row.addView(icon); row.addView(name); subTree.addView(row)
                }
            }
        }
    }
    private var selectedPath = ""
    private val selectedPaths = linkedSetOf<String>()
    private lateinit var editorTools: LinearLayout
    private lateinit var mainScroll: ScrollView
    private lateinit var editorPanel: LinearLayout
    private var cachedRepositories = JSONArray()
    private lateinit var allRepositoriesPanel: LinearLayout
    private lateinit var allRepositoriesList: LinearLayout
    private lateinit var allReposToggle: Button
    private var allRepositoriesExpanded = false
    private var showBookmarksOnly = false
    private var repositorySortKey = "Date"
    private var repositorySortDescending = true
    private lateinit var repositorySortSpinner: Spinner
    private lateinit var repositorySortDirection: Button
    private val selectedRepositoryNames = linkedSetOf<String>()
    private val bookmarkedRepositories = linkedSetOf<String>()

    private fun loadBookmarks() {
        bookmarkedRepositories.clear()
        bookmarkedRepositories.addAll(
            getSharedPreferences("repository_bookmarks", MODE_PRIVATE)
                .getStringSet("items", emptySet()) ?: emptySet()
        )
    }

    private fun saveBookmarks() {
        getSharedPreferences("repository_bookmarks", MODE_PRIVATE).edit()
            .putStringSet("items", bookmarkedRepositories.toSet()).apply()
    }
    private fun openFile(path: String) = runTask("Opening $path…") {
        val obj = request("GET", "${baseRepo()}/contents/${path.split("/").joinToString("/") { enc(it) }}?ref=${enc(branch.text.toString())}")
        val encoded = obj.optString("content").replace("\n","")
        if (encoded.isBlank() && obj.optLong("size", 0L) > 0L) throw Exception("GitHub did not return file content (large or unsupported file). Download/export it instead.")
        val content = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
        if (isLikelyImageFile(path, content)) {
            currentFile = null; currentSha = null
            runOnUiThread {
                pathLabel.text = path
                editor.setText("")
                try { showImagePreview(path, content); status("Image preview opened: $path") }
                catch (e: Exception) { status("Image cannot be previewed here; original file remains available: ${e.message}") }
            }
        } else if (isLikelyBinaryFile(path, content)) {
            currentFile = null; currentSha = null
            runOnUiThread { pathLabel.text = path; editor.setText(""); status("Binary file detected. It is not editable as text; use repository ZIP export to retrieve it.") }
        } else {
            val textContent = String(content, Charsets.UTF_8).removePrefix("\uFEFF")
            currentFile = path; currentSha = obj.optString("sha")
            runOnUiThread { pathLabel.text = path; editor.setText(textContent); status("Opened as text: $path") }
        }
    }
    private fun saveFile(path: String, message: String, delete: Boolean = false, newPath: String? = null) {
        val encodedPath = path.split("/").joinToString("/") { enc(it) }
        val fileUrl = "${baseRepo()}/contents/$encodedPath"
        // Always read the current remote version immediately before a write.
        // The cached SHA can be empty or stale after another operation/device update.
        val remote = request("GET", "$fileUrl?ref=${enc(branch.text.toString())}", allowNotFound = true)
        val remoteSha = remote.optString("sha").takeIf { it.isNotBlank() }
        val cachedSha = currentSha?.takeIf { path == currentFile && it.isNotBlank() }
        val body = JSONObject().put("message", message).put("branch", branch.text.toString())
        if (delete) {
            body.put("sha", remoteSha ?: cachedSha ?: throw Exception("Cannot delete: GitHub did not return the current file SHA. Refresh the repository and retry."))
        } else {
            body.put("content", android.util.Base64.encodeToString(editor.text.toString().toByteArray(), android.util.Base64.NO_WRAP))
            // GitHub requires SHA whenever the target path already exists.
            // Prefer the freshly fetched SHA; use the editor's cached SHA only as a fallback.
            (remoteSha ?: cachedSha)?.let { body.put("sha", it) }
        }
        val result = request(if (delete) "DELETE" else "PUT", fileUrl, body)
        if (!delete) {
            currentSha = result.optJSONObject("content")?.optString("sha")?.takeIf { it.isNotBlank() } ?: remoteSha
            currentFile = path
        }
        if (newPath != null) {
            val old = request("GET", "${baseRepo()}/contents/${path.split("/").joinToString("/") { enc(it) }}?ref=${enc(branch.text.toString())}")
            val bytes = android.util.Base64.decode(old.getString("content").replace("\n",""), android.util.Base64.DEFAULT)
            request("PUT", "${baseRepo()}/contents/${newPath.split("/").joinToString("/") { enc(it) }}",
                JSONObject().put("message","Move $path to $newPath").put("branch",branch.text.toString())
                    .put("content",android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP)))
            request("DELETE", "${baseRepo()}/contents/${path.split("/").joinToString("/") { enc(it) }}",
                JSONObject().put("message","Remove old path $path").put("branch",branch.text.toString()).put("sha",old.getString("sha")))
        }
    }
    private fun putRepositoryFile(path: String, bytes: ByteArray, message: String) {
        val encodedPath = path.split("/").joinToString("/") { enc(it) }
        val fileUrl = "${baseRepo()}/contents/$encodedPath"
        val existing = request("GET", "$fileUrl?ref=${enc(branch.text.toString())}", allowNotFound = true)
        val sha = existing.optString("sha").takeIf { it.isNotBlank() }
        val body = JSONObject().put("message", message).put("branch", branch.text.toString())
            .put("content", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
        if (sha != null) body.put("sha", sha)
        request("PUT", fileUrl, body)
    }

    // Remove one redundant ZIP wrapper directory only when every entry is inside it
    // and the directory clearly contains the actual project root.
    private fun normalizeProjectEntries(entries: List<Pair<String, ByteArray>>): List<Pair<String, ByteArray>> {
        if (entries.isEmpty()) return entries
        val firstParts = entries.map { it.first.trimStart('/').substringBefore('/') }.distinct()
        if (firstParts.size != 1 || entries.any { !it.first.contains('/') }) return entries
        val wrapper = firstParts.first()
        val stripped = entries.mapNotNull { (path, bytes) ->
            val clean = path.trimStart('/')
            if (!clean.startsWith("$wrapper/")) null else clean.removePrefix("$wrapper/").takeIf { it.isNotBlank() }?.let { it to bytes }
        }
        val rootNames = stripped.map { it.first.substringBefore('/') }.toSet()
        val hasProjectMarker = rootNames.any { it in setOf("settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts", "gradlew", "README.md", "package.json", "Cargo.toml", "pom.xml") }
        return if (stripped.isNotEmpty() && hasProjectMarker) stripped else entries
    }

    private fun prompt(title: String, hint: String, callback: (String) -> Unit) {
        val input = EditText(this).apply { this.hint = hint }
        android.app.AlertDialog.Builder(this).setTitle(title).setView(input)
            .setNegativeButton("Cancel", null).setPositiveButton("OK") { _, _ -> callback(input.text.toString()) }.show()
    }
    private fun addFile() = prompt("Add file", "file name (relative path)") { name ->
        val path = joinPath(name)
        runTask("Creating file…") { putRepositoryFile(path, byteArrayOf(), "Add $path"); loadTree() }
    }
    private fun addFolder() = prompt("Add folder", "folder name") { name ->
        val path = joinPath("$name/.gitkeep")
        runTask("Creating folder…") { putRepositoryFile(path, byteArrayOf(), "Add folder $name"); loadTree() }
    }
    private fun joinPath(name: String) = if (currentPath.isBlank()) name.trim('/') else "$currentPath/${name.trim('/')}"
    private fun commitChanges() {
        val path = currentFile ?: run { status("Open a file before committing"); return }
        runTask("Committing…") { saveFile(path,"Update $path"); currentSha = null; loadTree(); status("Committed $path") }
    }
    private fun deleteProject() {
        val ownerName = owner.text.toString().trim()
        val repoName = repo.text.toString().trim()
        if (ownerName.isBlank() || repoName.isBlank()) {
            status("Enter the repository Owner and Repository name before deleting")
            return
        }
        if (token.text.toString().trim().isBlank()) {
            status("Enter your GitHub token before deleting a repository")
            return
        }
        val expected = "$ownerName/$repoName"
        val input = EditText(this).apply { hint = "Type $repoName to confirm"; isSingleLine = true }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(TextView(this@MainActivity).apply {
                text = "Permanently delete $expected? This deletes the entire GitHub repository, not just its files. This action cannot be undone."
                textSize = 14f
            })
            addView(TextView(this@MainActivity).apply {
                text = "Type the repository name exactly:"
                textSize = 12f
                setPadding(0, dp(10), 0, 0)
            })
            addView(input)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Delete entire repository")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Permanently Delete") { _, _ ->
                if (input.text.toString().trim() != repoName) {
                    status("Deletion cancelled: repository name did not match")
                    return@setPositiveButton
                }
                runTask("Checking permission and deleting $expected…") {
                    activeToken = token.text.toString().trim()
                    if (activeToken.isBlank()) throw Exception("GitHub token is empty")
                    val repoInfo = request("GET", baseRepo())
                    val actualFullName = repoInfo.optString("full_name", expected)
                    if (!actualFullName.equals(expected, ignoreCase = true)) {
                        throw Exception("Repository identity mismatch. Expected $expected but GitHub returned $actualFullName")
                    }
                    request("DELETE", baseRepo())
                    runOnUiThread {
                        currentPath = ""
                        selectedPath = ""
                        selectedPaths.clear()
                        treeData = JSONArray()
                        tree.removeAllViews()
                        subTree.removeAllViews()
                        pathLabel.text = "No file selected"
                        editor.text.clear()
                        status("Repository $expected was deleted successfully")
                    }
                }
            }
            .show()
    }
    private fun replaceProject() = confirm("Replace repository contents with a ZIP project? Existing tracked files on the selected branch will be deleted.") {
        replaceOnImport = true
        chooseImportZip()
    }
    private fun stageTransfer(move: Boolean) {
        val chosen = (selectedPaths.toList() + listOf(selectedPath).filter { it.isNotBlank() })
            .map { it.trim('/') }.filter { it.isNotBlank() }.distinct()
        if (chosen.isEmpty()) { status("Select one or more files or folders first"); return }
        val roots = chosen.filter { candidate -> chosen.none { other -> other != candidate && candidate.startsWith("$other/") } }
        transferClipboard = roots
        transferClipboardMove = move
        transferClipboardRepository = "${owner.text.toString().trim()}/${repo.text.toString().trim()}"
        transferClipboardBranch = branch.text.toString().trim().ifBlank { "main" }
        status("${if (move) "Move" else "Copy"} ready: ${roots.size} item(s). Open the destination folder and tap Paste.")
    }

    private fun pasteItem() {
        if (transferClipboard.isEmpty()) { status("Nothing to paste. Select items and tap Copy or Move first."); return }
        val activeRepository = "${owner.text.toString().trim()}/${repo.text.toString().trim()}"
        val activeBranch = branch.text.toString().trim().ifBlank { "main" }
        if (activeRepository != transferClipboardRepository || activeBranch != transferClipboardBranch) {
            status("Clipboard belongs to ${transferClipboardRepository} • ${transferClipboardBranch}. Select and copy/move again for this repository/branch.")
            return
        }
        val destination = currentPath.trim('/')
        val mode = if (transferClipboardMove) "move" else "copy"
        confirm("${mode.replaceFirstChar { it.uppercase() }} ${transferClipboard.size} selected item(s) into ${destination.ifBlank { "repository root" }}? Existing destination files are protected from overwrite.") {
            runTask("${mode.replaceFirstChar { it.uppercase() }} in progress…") {
                val sourceRoots = transferClipboard.toList()
                val filePaths = linkedSetOf<String>()
                for (i in 0 until treeData.length()) {
                    val item = treeData.optJSONObject(i) ?: continue
                    if (item.optString("type") != "blob") continue
                    val path = item.optString("path")
                    if (sourceRoots.any { path == it || path.startsWith("$it/") }) filePaths.add(path)
                }
                if (filePaths.isEmpty()) throw Exception("No tracked files found under the selected items. Refresh the repository and retry.")
                val mappings = filePaths.sorted().map { source ->
                    val root = sourceRoots.firstOrNull { source == it || source.startsWith("$it/") }
                        ?: throw Exception("Could not map source path: $source")
                    val relative = source.removePrefix(root).trimStart('/')
                    val newRoot = listOf(destination, root.substringAfterLast('/')).filter { it.isNotBlank() }.joinToString("/")
                    val target = if (relative.isBlank()) newRoot else "$newRoot/$relative"
                    if (target == source || target.startsWith("$source/")) throw Exception("Destination cannot be inside the source item: $source")
                    source to target
                }
                if (mappings.map { it.second }.distinct().size != mappings.size) throw Exception("Two source items map to the same destination path")
                val sourceSet = filePaths.toSet()
                val existingTargets = mappings.map { it.second }.filter { target -> target !in sourceSet && sourceSet.none { it == target } && treeDataHasPath(target) }
                if (existingTargets.isNotEmpty()) throw Exception("Destination already contains: ${existingTargets.take(5).joinToString()}. Choose another folder to avoid overwriting existing files.")
                var transferred = 0
                for ((source, target) in mappings) {
                    val obj = request("GET", "${baseRepo()}/contents/${source.split("/").joinToString("/") { enc(it) }}?ref=${enc(branch.text.toString())}")
                    var encoded = obj.optString("content").replace("\n", "")
                    if (encoded.isBlank()) {
                        // Contents API omits content for some large files; fetch the Git blob instead.
                        val sha = treeDataSha(source) ?: throw Exception("GitHub omitted content and no Git blob SHA is available for $source")
                        encoded = request("GET", "${baseRepo()}/git/blobs/${enc(sha)}").optString("content").replace("\n", "")
                    }
                    if (encoded.isBlank()) throw Exception("GitHub returned no readable content for $source")
                    val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
                    putRepositoryFile(target, bytes, "${if (transferClipboardMove) "Move" else "Copy"} $source to $target")
                    transferred++
                }
                if (transferClipboardMove) {
                    // Delete only after all destination writes succeed. Each delete uses a fresh SHA.
                    for (source in sourceRoots) {
                        val paths = filePaths.filter { it == source || it.startsWith("$source/") }
                            .sortedByDescending { it.count { c -> c == '/' } }
                        for (path in paths) {
                            val latest = request("GET", "${baseRepo()}/contents/${path.split("/").joinToString("/") { enc(it) }}?ref=${enc(branch.text.toString())}")
                            val sha = latest.optString("sha").takeIf { it.isNotBlank() } ?: throw Exception("Missing current SHA for $path; destination was created but source cleanup stopped")
                            request("DELETE", "${baseRepo()}/contents/${path.split("/").joinToString("/") { enc(it) }}", JSONObject()
                                .put("message", "Move $path").put("branch", branch.text.toString()).put("sha", sha))
                        }
                    }
                }
                transferClipboard = emptyList()
                transferClipboardMove = false
                transferClipboardRepository = ""; transferClipboardBranch = ""
                selectedPaths.clear(); selectedPath = ""
                status("${if (mode == "move") "Moved" else "Copied"} $transferred file(s). Refreshing repository…")
                loadTree()
            }
        }
    }
    private fun treeDataHasPath(path: String): Boolean {
        for (i in 0 until treeData.length()) {
            if (treeData.optJSONObject(i)?.optString("path") == path) return true
        }
        return false
    }

    private fun treeDataSha(path: String): String? {
        for (i in 0 until treeData.length()) {
            val item = treeData.optJSONObject(i) ?: continue
            if (item.optString("path") == path) return item.optString("sha").takeIf { it.isNotBlank() }
        }
        return null
    }

    // Share selected files/folders, or the whole repository when nothing is selected, as a ZIP.
    // Android's Sharesheet lets the user choose messaging, cloud storage, or another compatible app.
    private fun shareRepositoryContent() {
        runTask("Preparing repository share ZIP…") {
            activeToken = token.text.toString().trim()
            if (activeToken.isBlank()) throw Exception("Enter and verify a GitHub token before sharing repository content")
            requireRepositoryFields()
            val roots = if (selectedPaths.isEmpty()) listOf("") else selectedPaths.filter { candidate ->
                selectedPaths.none { other -> other != candidate && candidate.startsWith("$other/") }
            }
            val files = mutableListOf<String>()
            for (i in 0 until treeData.length()) {
                val item = treeData.optJSONObject(i) ?: continue
                if (item.optString("type") != "blob") continue
                val path = item.optString("path")
                if (roots.any { it.isBlank() || path == it || path.startsWith("$it/") }) files.add(path)
            }
            if (files.isEmpty()) throw Exception("No tracked files found for sharing. Refresh the repository first.")
            val outDir = java.io.File(cacheDir, "shared_repository").apply { mkdirs() }
            val safeRepo = repo.text.toString().trim().ifBlank { "repository" }.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val zipFile = java.io.File(outDir, "${safeRepo}_${System.currentTimeMillis()}_share.zip")
            java.util.zip.ZipOutputStream(java.io.BufferedOutputStream(java.io.FileOutputStream(zipFile))).use { zip ->
                var completed = 0
                for (path in files) {
                    val encodedPath = path.split("/").joinToString("/") { enc(it) }
                    val obj = request("GET", "${baseRepo()}/contents/$encodedPath?ref=${enc(branch.text.toString().trim().ifBlank { "main" })}")
                    var content = obj.optString("content").replace("\n", "")
                    if (content.isBlank() && obj.optLong("size", 0L) > 0L) {
                        val sha = obj.optString("sha").ifBlank { treeDataSha(path).orEmpty() }
                        if (sha.isBlank()) throw Exception("GitHub did not return a blob ID for $path")
                        content = request("GET", "${baseRepo()}/git/blobs/$sha").optString("content").replace("\n", "")
                    }
                    if (content.isBlank() && obj.optLong("size", 0L) > 0L) throw Exception("GitHub did not return downloadable content for $path")
                    val bytes = android.util.Base64.decode(content, android.util.Base64.DEFAULT)
                    zip.putNextEntry(java.util.zip.ZipEntry(path)); zip.write(bytes); zip.closeEntry()
                    completed++
                    status("Preparing share ZIP: $completed / ${files.size} files…")
                }
            }
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", zipFile)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "${repo.text.toString().trim()} repository files")
                putExtra(Intent.EXTRA_TEXT, "${owner.text.toString().trim()}/${repo.text.toString().trim()} • branch ${branch.text.toString().trim()}")
                clipData = android.content.ClipData.newUri(contentResolver, "Repository ZIP", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runOnUiThread {
                try { startActivity(Intent.createChooser(send, "Share repository ZIP")); status("Share ZIP ready (${files.size} files)") }
                catch (e: Exception) { status("Could not open Android Sharesheet: ${e.message}") }
            }
        }
    }


    // General-purpose file intake: accepts every MIME type and preserves original bytes.
    private fun chooseImportFiles() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(i, 4103)
    }

    private fun importSelectedFiles(uris: List<Uri>) {
        importDocumentFiles(uris.map { displayName(it) to it })
    }

    private fun importDocumentFiles(files: List<Pair<String, Uri>>) = runTask("Importing selected files…") {
        activeToken = token.text.toString().trim()
        if (activeToken.isBlank()) throw Exception("Enter and verify a GitHub token before importing")
        requireRepositoryFields()
        if (files.isEmpty()) throw Exception("No files were selected")
        val branchName = branch.text.toString().trim().ifBlank { "main" }
        val ref = request("GET", "${baseRepo()}/git/ref/heads/${enc(branchName)}")
        val parentSha = ref.getJSONObject("object").getString("sha")
        val parentCommit = request("GET", "${baseRepo()}/git/commits/$parentSha")
        val baseTreeSha = parentCommit.getJSONObject("tree").getString("sha")
        val treeItems = JSONArray()
        val existingTree = request("GET", "${baseRepo()}/git/trees/$baseTreeSha?recursive=1").optJSONArray("tree") ?: JSONArray()
        val existingPaths = mutableSetOf<String>()
        for (i in 0 until existingTree.length()) {
            val item = existingTree.getJSONObject(i)
            if (item.optString("type") == "blob") existingPaths.add(item.optString("path"))
        }
        val usedNames = mutableSetOf<String>()
        var uploaded = 0
        // Base64 JSON uploads temporarily expand data in memory; keep this conservative.
        val maxFileBytes = 15L * 1024L * 1024L

        for ((relativeName, uri) in files) {
            val safeParts = relativeName.replace('\\', '/').split('/').filter { it.isNotBlank() }
            if (safeParts.isEmpty() || safeParts.any { it == "." || it == ".." }) {
                throw Exception("Unsafe imported file path: $relativeName")
            }
            val originalName = safeParts.last().replace(Regex("[\\u0000-\\u001F]"), "_")
                .ifBlank { "imported-file-${uploaded + 1}" }
            val subfolder = safeParts.dropLast(1).joinToString("/")
            val folderPrefix = listOf(currentPath.trim('/'), subfolder).filter { it.isNotBlank() }.joinToString("/")
                .let { if (it.isBlank()) "" else "$it/" }
            val dot = originalName.lastIndexOf('.')
            val stem = if (dot > 0) originalName.substring(0, dot) else originalName
            val ext = if (dot > 0) originalName.substring(dot) else ""
            var suffix = 1
            var targetName: String
            do {
                targetName = folderPrefix + if (suffix == 1) originalName else "$stem ($suffix)$ext"
                suffix++
            } while (targetName in existingPaths || !usedNames.add(targetName))

            val temp = java.io.File(cacheDir, "agt_import_${System.nanoTime()}.bin")
            try {
                contentResolver.openInputStream(uri)?.use { input ->
                    java.io.FileOutputStream(temp).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > maxFileBytes) throw Exception("$originalName exceeds the 15 MB per-file limit for this import method")
                            output.write(buffer, 0, n)
                        }
                    }
                } ?: throw Exception("Cannot read $originalName")
                val bytes = temp.readBytes()
                val blob = request("POST", "${baseRepo()}/git/blobs",
                    JSONObject().put("content", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
                        .put("encoding", "base64"))
                treeItems.put(JSONObject().put("path", targetName).put("mode", "100644")
                    .put("type", "blob").put("sha", blob.getString("sha")))
                uploaded++
                status("Importing files: $uploaded / ${files.size}…")
            } finally {
                temp.delete()
            }
        }
        val newTree = request("POST", "${baseRepo()}/git/trees",
            JSONObject().put("base_tree", baseTreeSha).put("tree", treeItems))
        val commit = request("POST", "${baseRepo()}/git/commits",
            JSONObject().put("message", "Import $uploaded file(s)")
                .put("tree", newTree.getString("sha")).put("parents", JSONArray().put(parentSha)))
        request("PATCH", "${baseRepo()}/git/refs/heads/${enc(branchName)}",
            JSONObject().put("sha", commit.getString("sha")).put("force", false))
        status("File import complete: $uploaded file(s) added in one Git commit")
        loadTree()
    }


    private fun chooseImportFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        startActivityForResult(intent, 4104)
    }

    private fun collectFolderFiles(folder: DocumentFile, prefix: String = ""): List<Pair<String, Uri>> {
        val collected = mutableListOf<Pair<String, Uri>>()
        for (child in folder.listFiles()) {
            val name = child.name ?: continue
            val relative = if (prefix.isBlank()) name else "$prefix/$name"
            if (child.isDirectory) {
                collected.addAll(collectFolderFiles(child, relative))
            } else if (child.isFile) {
                collected.add(relative to child.uri)
            }
        }
        return collected
    }

    private fun isLikelyImageFile(path: String, bytes: ByteArray): Boolean {
        val ext = path.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
        if (ext in setOf("png","jpg","jpeg","gif","webp","bmp","tif","tiff","heic","heif","avif","ico")) return true
        if (bytes.size >= 8) {
            if (bytes.copyOfRange(0,8).contentEquals(byteArrayOf(0x89.toByte(),0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a))) return true
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) return true
            if (String(bytes.copyOfRange(0, minOf(6, bytes.size)), Charsets.US_ASCII).startsWith("GIF8")) return true
            if (String(bytes.copyOfRange(0, minOf(4, bytes.size)), Charsets.US_ASCII) == "RIFF" &&
                bytes.size >= 12 && String(bytes.copyOfRange(8,12), Charsets.US_ASCII) == "WEBP") return true
        }
        return false
    }

    private fun isLikelyBinaryFile(path: String, bytes: ByteArray): Boolean {
        val ext = path.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
        val binaryExtensions = setOf(
            "zip","7z","rar","gz","gzip","bz2","xz","tar","pdf","doc","docx","xls","xlsx","ppt","pptx",
            "apk","aab","dex","jar","class","so","dll","exe","bin","db","sqlite","sqlite3",
            "mp3","wav","ogg","flac","aac","m4a","mp4","mkv","avi","mov","webm",
            "ttf","otf","woff","woff2","psd","ai","eps","icns"
        )
        if (ext in binaryExtensions) return true
        val sample = bytes.take(8192)
        if (sample.any { it == 0.toByte() }) return true
        if (sample.isEmpty()) return false
        val controls = sample.count { b ->
            val value = b.toInt() and 0xff
            value < 0x09 || value in 0x0E..0x1F
        }
        return controls.toDouble() / sample.size.toDouble() > 0.02
    }

    private fun showImagePreview(path: String, bytes: ByteArray) {
        val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        var sample = 1
        while (options.outWidth / sample > 1800 || options.outHeight / sample > 1800) sample *= 2
        val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw Exception("This Android version cannot preview this image format")
        val image = ImageView(this).apply {
            setImageBitmap(bitmap)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(12,12,12,12)
        }
        val scroll = ScrollView(this).apply { addView(image) }
        android.app.AlertDialog.Builder(this).setTitle(path).setView(scroll)
            .setPositiveButton("Close", null).show()
    }

    private fun importProject() { replaceOnImport = false; chooseImportArchive() }
    private fun chooseImportZip() = chooseImportArchive()
    private fun chooseImportArchive() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "application/zip", "application/x-tar", "application/gzip",
                "application/x-gzip", "application/x-bzip2", "application/x-xz",
                "application/x-7z-compressed", "application/vnd.rar", "application/x-rar-compressed",
                "application/octet-stream"
            ))
        }
        startActivityForResult(i, 4101)
    }

    private fun displayName(uri: Uri): String {
        var name = "imported-file"
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) name = cursor.getString(0) ?: name
        }
        return name
    }

    // Imports ZIP, TAR (including compressed TAR), standalone GZIP/BZIP2/XZ,
    // 7Z and RAR archives. Every extracted path is checked before writing.
    private fun extractArchive(uri: Uri, tempRoot: java.io.File): MutableList<Pair<String, java.io.File>> {
        val originalName = displayName(uri)
        val lower = originalName.lowercase(java.util.Locale.ROOT)
        val extracted = mutableListOf<Pair<String, java.io.File>>()

        fun safeOutput(rawEntryName: String): java.io.File {
            val normalized = rawEntryName.replace('\\', '/')
            if (normalized.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(normalized)) {
                throw Exception("Unsafe absolute archive path: $rawEntryName")
            }
            val segments = normalized.split('/').filter { it.isNotBlank() }
            if (segments.isEmpty() || segments.any { it == "." || it == ".." }) {
                throw Exception("Unsafe archive entry path: $rawEntryName")
            }
            val output = java.io.File(tempRoot, segments.joinToString("/"))
            val root = tempRoot.canonicalFile
            val canonical = output.canonicalFile
            if (!canonical.path.startsWith(root.path + java.io.File.separator)) {
                throw Exception("Unsafe archive entry path: $rawEntryName")
            }
            canonical.parentFile?.mkdirs()
            return canonical
        }

        fun copyUriToTemp(suffix: String): java.io.File {
            val archiveFile = java.io.File.createTempFile("source-", suffix, tempRoot)
            try {
                contentResolver.openInputStream(uri)?.use { input ->
                    java.io.FileOutputStream(archiveFile).use { output -> input.copyTo(output, 64 * 1024) }
                } ?: throw Exception("Cannot open selected archive")
                return archiveFile
            } catch (e: Exception) {
                archiveFile.delete()
                throw e
            }
        }

        if (lower.endsWith(".zip")) {
            contentResolver.openInputStream(uri)?.use { raw ->
                java.util.zip.ZipInputStream(java.io.BufferedInputStream(raw)).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        val rawName = entry.name.replace('\\', '/')
                        if (!entry.isDirectory) {
                            val out = safeOutput(rawName)
                            java.io.BufferedOutputStream(java.io.FileOutputStream(out)).use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    val count = zip.read(buffer)
                                    if (count < 0) break
                                    output.write(buffer, 0, count)
                                }
                            }
                            extracted.add(rawName to out)
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
            } ?: throw Exception("Cannot open selected ZIP file")
            return extracted
        }

        if (lower.endsWith(".7z")) {
            val archiveFile = copyUriToTemp(".7z")
            try {
                SevenZFile.builder().setFile(archiveFile).get().use { sevenZip ->
                    var entry = sevenZip.nextEntry
                    while (entry != null) {
                        val rawName = entry.name ?: ""
                        if (!entry.isDirectory) {
                            val out = safeOutput(rawName)
                            java.io.BufferedOutputStream(java.io.FileOutputStream(out)).use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    val count = sevenZip.read(buffer)
                                    if (count < 0) break
                                    output.write(buffer, 0, count)
                                }
                            }
                            extracted.add(rawName to out)
                        }
                        entry = sevenZip.nextEntry
                    }
                }
            } finally {
                archiveFile.delete()
            }
            return extracted
        }

        if (lower.endsWith(".rar")) {
            val archiveFile = copyUriToTemp(".rar")
            try {
                JunrarArchive(archiveFile).use { rar ->
                    while (true) {
                        val header = rar.nextFileHeader() ?: break
                        val rawName = header.fileName ?: ""
                        if (!header.isDirectory) {
                            val out = safeOutput(rawName)
                            java.io.BufferedOutputStream(java.io.FileOutputStream(out)).use { output ->
                                rar.extractFile(header, output)
                            }
                            extracted.add(rawName to out)
                        }
                    }
                }
            } finally {
                archiveFile.delete()
            }
            return extracted
        }

        val raw = contentResolver.openInputStream(uri) ?: throw Exception("Cannot open selected archive")
        val buffered = java.io.BufferedInputStream(raw)
        val decompressed: java.io.InputStream = try {
            CompressorStreamFactory().createCompressorInputStream(buffered)
        } catch (_: CompressorException) {
            buffered
        }
        val archiveProbe = java.io.BufferedInputStream(decompressed)
        try {
            val archiveInput = try {
                ArchiveStreamFactory().createArchiveInputStream(archiveProbe)
            } catch (_: ArchiveException) {
                null
            }
            if (archiveInput != null) {
                // Use the explicit Commons Compress API methods. Kotlin does not
                // expose getNextEntry() as a synthetic nextEntry property here.
                val archiveStream =
                    archiveInput as org.apache.commons.compress.archivers.ArchiveInputStream<*>
                archiveStream.use { archive ->
                    while (true) {
                        val entry = archive.getNextEntry() ?: break
                        val rawName = entry.name.replace('\\', '/')
                        if (!entry.isDirectory) {
                            val out = safeOutput(rawName)
                            java.io.BufferedOutputStream(java.io.FileOutputStream(out)).use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    val count = archive.read(buffer, 0, buffer.size)
                                    if (count < 0) break
                                    if (count == 0) continue
                                    output.write(buffer, 0, count)
                                }
                            }
                            extracted.add(rawName to out)
                        }
                    }
                }
            } else {
                var outputName = originalName
                listOf(".gz", ".gzip", ".bz2", ".bzip2", ".xz").firstOrNull { lower.endsWith(it) }?.let {
                    outputName = originalName.dropLast(it.length)
                }
                if (outputName.isBlank()) outputName = "decompressed-file"
                val safeName = outputName.substringAfterLast('/').ifBlank { "decompressed-file" }
                val out = safeOutput(safeName)
                java.io.BufferedOutputStream(java.io.FileOutputStream(out)).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = archiveProbe.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
                extracted.add(safeName to out)
            }
        } finally {
            archiveProbe.close()
        }
        return extracted
    }

    private fun exportGreenBuildProjects() {
        activeToken = token.text.toString().trim()
        if (activeToken.isBlank()) {
            status("Enter a GitHub token with repository read access first")
            return
        }
        val picker = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
            putExtra(Intent.EXTRA_TITLE, "AndroidGitHubTransfer_Green_Build_Projects.zip")
        }
        pendingGreenBuildExport = true
        startActivityForResult(picker, 4105)
    }

    private var pendingGreenBuildExport = false

    private fun exportRepositoriesWithGreenBuild(destination: Uri) = runTask("Checking GitHub Actions and exporting successful projects…") {
        activeToken = token.text.toString().trim()
        if (activeToken.isBlank()) throw Exception("Enter a GitHub token with repository read access")
        val repos = requestArray("GET", "/user/repos?per_page=100&sort=updated")
        var exported = 0
        var checked = 0
        contentResolver.openOutputStream(destination, "w")?.use { raw ->
            java.util.zip.ZipOutputStream(java.io.BufferedOutputStream(raw)).use { zip ->
                for (i in 0 until repos.length()) {
                    val r = repos.optJSONObject(i) ?: continue
                    val fullName = r.optString("full_name")
                    val defaultBranch = r.optString("default_branch").ifBlank { "main" }
                    if (fullName.isBlank()) continue
                    checked++
                    status("Checking build: $checked / ${repos.length()} • $fullName")
                    val runs = try {
                        request("GET", "/repos/$fullName/actions/runs?per_page=1&branch=${enc(defaultBranch)}")
                            .optJSONArray("workflow_runs")
                    } catch (_: Exception) { null }
                    val latest = runs?.optJSONObject(0) ?: continue
                    if (latest.optString("status") != "completed" || latest.optString("conclusion") != "success") continue
                    val sha = latest.optString("head_sha")
                    if (sha.isBlank()) continue
                    val commitInfo = request("GET", "/repos/$fullName/commits/$sha")
                    val treeSha = commitInfo.optJSONObject("commit")?.optJSONObject("tree")?.optString("sha").orEmpty()
                    if (treeSha.isBlank()) continue
                    val tree = request("GET", "/repos/$fullName/git/trees/$treeSha?recursive=1").optJSONArray("tree") ?: continue
                    var filesAdded = 0
                    for (j in 0 until tree.length()) {
                        val item = tree.optJSONObject(j) ?: continue
                        if (item.optString("type") != "blob") continue
                        val filePath = item.optString("path")
                        val blobSha = item.optString("sha")
                        if (filePath.isBlank() || blobSha.isBlank()) continue
                        val blob = request("GET", "/repos/$fullName/git/blobs/$blobSha")
                        val encoded = blob.optString("content").replace("\n", "")
                        if (encoded.isBlank()) continue
                        val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
                        zip.putNextEntry(java.util.zip.ZipEntry("${fullName.substringAfter('/')}/$filePath"))
                        zip.write(bytes)
                        zip.closeEntry()
                        filesAdded++
                    }
                    if (filesAdded > 0) exported++
                }
            }
        } ?: throw Exception("Could not open the selected ZIP destination")
        greenBuildExportState = if (exported > 0) "success" else "failure"
        runOnUiThread {
            if (::greenBuildButton.isInitialized) {
                greenBuildButton.text = if (exported > 0) "EXPORT GREEN BUILDS ●" else "EXPORT GREEN BUILDS ●"
                greenBuildButton.setTextColor(if (exported > 0) Color.rgb(20, 125, 45) else Color.RED)
                greenBuildButton.setBackgroundTintList(android.content.res.ColorStateList.valueOf(if (exported > 0) Color.rgb(198, 239, 206) else Color.rgb(255, 220, 220)))
            }
            Toast.makeText(this, if (exported > 0) "Exported $exported project(s) with successful latest builds" else "No project with a successful latest build was exported", Toast.LENGTH_LONG).show()
        }
        status("Green-build export finished: $exported project(s) exported")
    }


    private fun showCommitHistory() {
        activeToken = token.text.toString().trim()
        if (activeToken.isBlank()) { status("Enter and verify a GitHub token first"); return }
        try { requireRepositoryFields() } catch (e: Exception) { status("Error: ${e.message}"); return }
        val saved = getSharedPreferences("commit_history", MODE_PRIVATE)
            .getString("${owner.text.toString().trim()}/${repo.text.toString().trim()}", null)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val info = TextView(this).apply {
            text = "Choose one or more commits. Select ZIP for complete project snapshots or Changed Files for only files modified by each commit."
            textSize = 12f
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }
        box.addView(info)
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val actionsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = true
            addView(actions)
            layoutParams = LinearLayout.LayoutParams(-1, dp(57))
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(list); layoutParams = LinearLayout.LayoutParams(-1, dp(330)) }
        box.addView(actionsScroll)
        box.addView(scroll)
        val checks = mutableListOf<Pair<JSONObject, CheckBox>>()
        fun render(items: JSONArray) {
            list.removeAllViews(); checks.clear()
            for (i in 0 until items.length()) {
                val c = items.optJSONObject(i) ?: continue
                val commit = c.optJSONObject("commit") ?: JSONObject()
                val author = commit.optJSONObject("author") ?: JSONObject()
                val sha = c.optString("sha")
                val message = commit.optString("message").substringBefore('\n')
                val cb = CheckBox(this).apply {
                    text = "${sha.take(10)}  •  ${author.optString("name", "Unknown")}\n${author.optString("date")}\n$message"
                    textSize = 11f
                    setPadding(dp(3), dp(3), dp(3), dp(3))
                }
                list.addView(cb)
                checks.add(c to cb)
            }
        }
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Commit History • ${owner.text}/${repo.text}")
            .setView(box)
            .setNegativeButton("Close", null)
            .setPositiveButton("Download ZIP", null)
            .setNeutralButton("Changed Files", null)
            .create()
        actions.addView(button("REFRESH") {
            runTask("Loading GitHub commit history…") {
                val path = "${baseRepo()}/commits?sha=${enc(branch.text.toString().trim().ifBlank { "main" })}&per_page=100"
                val arr = requestArray("GET", path)
                commitHistoryCache = arr
                runOnUiThread { render(arr); info.text = "Loaded ${arr.length()} commits. Select the commits to export." }
                status("Loaded ${arr.length()} commits")
            }
        })
        actions.addView(button("SELECT ALL") { checks.forEach { it.second.isChecked = true } })
        actions.addView(button("CLEAR") { checks.forEach { it.second.isChecked = false } })
        actions.addView(button("SAVE HISTORY") {
            if (commitHistoryCache.length() == 0) { status("Refresh history first"); return@button }
            getSharedPreferences("commit_history", MODE_PRIVATE).edit()
                .putString("${owner.text.toString().trim()}/${repo.text.toString().trim()}", commitHistoryCache.toString()).apply()
            status("Saved ${commitHistoryCache.length()} commits for offline viewing")
        })
        actions.addView(button("PATCH / DIFF") {
            val chosen = checks.filter { it.second.isChecked }.map { it.first }
            if (chosen.isEmpty()) { status("Select at least one commit"); return@button }
            pendingCommitSelections = chosen
            pendingCommitExportMode = "patch"
            createCommitExportDocument("text/plain", "${repo.text}-commit-patches.txt", 4112)
            dialog.dismiss()
        })
        actions.addView(button("LOAD SAVED") {
            val latestSaved = getSharedPreferences("commit_history", MODE_PRIVATE)
                .getString("${owner.text.toString().trim()}/${repo.text.toString().trim()}", null)
            if (latestSaved.isNullOrBlank()) { status("No saved history for this repository"); return@button }
            try {
                val arr = JSONArray(latestSaved); commitHistoryCache = arr; render(arr)
                info.text = "Showing ${arr.length()} saved commits (offline copy). Refresh to get current history."
            } catch (e: Exception) { status("Error: Saved history is invalid") }
        })
        dialog.setOnShowListener {
            dialog.getButton(-1).setOnClickListener {
                val chosen = checks.filter { it.second.isChecked }.map { it.first }
                if (chosen.isEmpty()) { status("Select at least one commit"); return@setOnClickListener }
                pendingCommitSelections = chosen
                pendingCommitExportMode = "full"
                createCommitExportDocument("application/zip", "${repo.text}-commit-snapshots.zip", 4110)
                dialog.dismiss()
            }
            dialog.getButton(-3).setOnClickListener {
                val chosen = checks.filter { it.second.isChecked }.map { it.first }
                if (chosen.isEmpty()) { status("Select at least one commit"); return@setOnClickListener }
                pendingCommitSelections = chosen
                pendingCommitExportMode = "changed"
                createCommitExportDocument("application/zip", "${repo.text}-changed-files.zip", 4111)
                dialog.dismiss()
            }
        }
        render(commitHistoryCache)
        if (commitHistoryCache.length() == 0 && !saved.isNullOrBlank()) {
            try { commitHistoryCache = JSONArray(saved); render(commitHistoryCache); info.text = "Showing saved history. Tap REFRESH for current history." } catch (_: Exception) {}
        }
        dialog.show()
    }

    private fun createCommitExportDocument(mime: String, filename: String, requestCode: Int) {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
            putExtra(Intent.EXTRA_TITLE, filename)
        }
        startActivityForResult(intent, requestCode)
    }

    private fun exportSelectedCommitArchives(destination: Uri, changedOnly: Boolean) = runTask(
        if (changedOnly) "Downloading changed files from selected commits…" else "Downloading complete selected commit snapshots…"
    ) {
        activeToken = token.text.toString().trim()
        if (activeToken.isBlank()) throw Exception("Enter a GitHub token first")
        requireRepositoryFields()
        var count = 0
        contentResolver.openOutputStream(destination, "w")?.use { raw ->
            java.util.zip.ZipOutputStream(java.io.BufferedOutputStream(raw)).use { zip ->
                for (commitItem in pendingCommitSelections) {
                    val sha = commitItem.optString("sha")
                    if (sha.isBlank()) continue
                    val prefix = sha.take(10)
                    if (changedOnly) {
                        val details = request("GET", "${baseRepo()}/commits/${enc(sha)}")
                        val files = details.optJSONArray("files") ?: JSONArray()
                        for (i in 0 until files.length()) {
                            val file = files.optJSONObject(i) ?: continue
                            val path = file.optString("filename")
                            val state = file.optString("status")
                            if (path.isBlank() || state == "removed") continue
                            val blobSha = file.optString("sha")
                            if (blobSha.isBlank()) continue
                            val blob = request("GET", "${baseRepo()}/git/blobs/$blobSha")
                            val encoded = blob.optString("content").replace("\n", "")
                            if (encoded.isBlank()) continue
                            val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
                            zip.putNextEntry(java.util.zip.ZipEntry("$prefix/$path"))
                            zip.write(bytes); zip.closeEntry(); count++
                        }
                    } else {
                        val details = request("GET", "${baseRepo()}/commits/${enc(sha)}")
                        val treeSha = details.getJSONObject("commit").getJSONObject("tree").getString("sha")
                        val treeResponse = request("GET", "${baseRepo()}/git/trees/$treeSha?recursive=1")
                        if (treeResponse.optBoolean("truncated")) {
                            throw Exception("GitHub truncated the file tree for commit $prefix. Export this large repository in smaller parts.")
                        }
                        val treeItems = treeResponse.optJSONArray("tree") ?: JSONArray()
                        for (i in 0 until treeItems.length()) {
                            val item = treeItems.optJSONObject(i) ?: continue
                            if (item.optString("type") != "blob") continue
                            val path = item.optString("path")
                            val blobSha = item.optString("sha")
                            if (path.isBlank() || blobSha.isBlank()) continue
                            val blob = request("GET", "${baseRepo()}/git/blobs/$blobSha")
                            val encoded = blob.optString("content").replace("\n", "")
                            if (encoded.isBlank()) continue
                            val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
                            zip.putNextEntry(java.util.zip.ZipEntry("$prefix/$path"))
                            zip.write(bytes); zip.closeEntry(); count++
                            status("Commit ${prefix}: downloaded $count files…")
                        }
                    }
                }
            }
        } ?: throw Exception("Could not open the selected ZIP destination")
        status("Commit export complete: $count files saved")
    }

    private fun exportSelectedCommitPatches(destination: Uri) = runTask("Downloading selected Commit patches…") {
        activeToken = token.text.toString().trim()
        if (activeToken.isBlank()) throw Exception("Enter a GitHub token first")
        requireRepositoryFields()
        val text = buildString {
            appendLine("Commit patches • ${owner.text}/${repo.text}")
            for (item in pendingCommitSelections) {
                val sha = item.optString("sha")
                val details = request("GET", "${baseRepo()}/commits/${enc(sha)}")
                appendLine("\n${"=".repeat(72)}")
                appendLine("Commit: $sha")
                appendLine(details.optJSONObject("commit")?.optString("message").orEmpty())
                val files = details.optJSONArray("files") ?: JSONArray()
                for (i in 0 until files.length()) {
                    val f = files.optJSONObject(i) ?: continue
                    appendLine("\n--- ${f.optString("filename")} (${f.optString("status")})")
                    appendLine(f.optString("patch", "[Patch not supplied by GitHub for this file]"))
                }
            }
        }
        contentResolver.openOutputStream(destination, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(text) }
            ?: throw Exception("Could not open the patch TXT destination")
        status("Saved patches for ${pendingCommitSelections.size} commits")
    }

    private fun exportProject() {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "application/zip"
            putExtra(Intent.EXTRA_TITLE, "${repo.text}.zip")
        }
        startActivityForResult(i, 4102)
    }

    private fun exportCurrentRepository(destination: Uri) = runTask("Downloading current project ZIP…") {
        activeToken = token.text.toString().trim()
        if (activeToken.isBlank()) throw Exception("Enter a GitHub token first")
        requireRepositoryFields()
        val ref = branch.text.toString().trim().ifBlank { "main" }
        val commit = request("GET", "${baseRepo()}/commits/${enc(ref)}")
        val treeSha = commit.getJSONObject("commit").getJSONObject("tree").getString("sha")
        val tree = request("GET", "${baseRepo()}/git/trees/$treeSha?recursive=1").optJSONArray("tree")
            ?: throw Exception("Could not read repository files")
        var count = 0
        contentResolver.openOutputStream(destination, "w")?.use { raw ->
            java.util.zip.ZipOutputStream(java.io.BufferedOutputStream(raw)).use { zip ->
                for (i in 0 until tree.length()) {
                    val item = tree.optJSONObject(i) ?: continue
                    if (item.optString("type") != "blob") continue
                    val filePath = item.optString("path")
                    val sha = item.optString("sha")
                    if (filePath.isBlank() || sha.isBlank()) continue
                    val blob = request("GET", "${baseRepo()}/git/blobs/$sha")
                    val encoded = blob.optString("content").replace("\n", "")
                    if (encoded.isBlank()) continue
                    val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
                    zip.putNextEntry(java.util.zip.ZipEntry(filePath))
                    zip.write(bytes)
                    zip.closeEntry()
                    count++
                    status("Downloading project: $count files…")
                }
            }
        } ?: throw Exception("Could not open the ZIP destination")
        status("Project download complete: $count files")
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == CREATE_REPOSITORY_LIST_TXT) {
            if (resultCode == RESULT_OK && data?.data != null) writeRepositoryListTxt(data.data!!)
            else status("Repository list save cancelled")
            return
        }
        if (requestCode == CREATE_ALL_REPOSITORIES_TXT) {
            if (resultCode == RESULT_OK && data?.data != null) writeAllRepositoriesTxt(data.data!!)
            else status("All repositories TXT save cancelled")
            return
        }
        if (requestCode == 4105) {
            pendingGreenBuildExport = false
            if (resultCode == RESULT_OK && data?.data != null) exportRepositoriesWithGreenBuild(data.data!!)
            else {
                greenBuildExportState = "failure"
                status("Green-build export cancelled")
            }
            return
        }
        if (requestCode == 4110 || requestCode == 4111 || requestCode == 4112) {
            if (resultCode == RESULT_OK && data?.data != null) {
                val uri = data.data!!
                if (requestCode == 4112) exportSelectedCommitPatches(uri)
                else exportSelectedCommitArchives(uri, requestCode == 4111)
            } else status("Commit export cancelled")
            return
        }
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == 4102) {
            data.data?.let { exportCurrentRepository(it) }
            return
        }
        if (requestCode == 4103) {
            val selected = mutableListOf<Uri>()
            data.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) selected.add(clip.getItemAt(i).uri)
            } ?: data.data?.let { selected.add(it) }
            if (selected.isNotEmpty()) importSelectedFiles(selected) else status("No files were selected")
            return
        }
        if (requestCode == 4104) {
            val treeUri = data.data ?: run { status("Folder selection cancelled"); return }
            try {
                val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                contentResolver.takePersistableUriPermission(treeUri, flags)
            } catch (_: Exception) { }
            val root = DocumentFile.fromTreeUri(this, treeUri)
                ?: run { status("Could not open the selected folder"); return }
            val files = collectFolderFiles(root)
            if (files.isEmpty()) status("The selected folder contains no files")
            else importDocumentFiles(files)
            return
        }
        if (data.data == null) return
        val uri = data.data!!
        if (requestCode == 4101) runTask("Extracting archive and preparing one Git commit…") {
            activeToken = token.text.toString().trim()
            if (activeToken.isBlank()) throw Exception("Enter and verify a GitHub token before importing")
            requireRepositoryFields()
            val tempRoot = java.io.File(cacheDir, "agt_zip_import_${System.currentTimeMillis()}")
            if (!tempRoot.mkdirs()) throw Exception("Could not create temporary extraction folder")
            val extracted = mutableListOf<Pair<String, java.io.File>>()
            try {
                extracted.addAll(extractArchive(uri, tempRoot))
                if (extracted.isEmpty()) throw Exception("Archive contains no files")
                val firstParts = extracted.map { it.first.substringBefore('/') }.distinct()
                val stripWrapper = firstParts.size == 1 && extracted.all { it.first.contains('/') } &&
                    extracted.any { it.first.substringAfter('/', "").substringBefore('/') in
                        setOf("settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts", "gradlew", "README.md", "package.json", "Cargo.toml", "pom.xml") }
                val projectFiles = extracted.mapNotNull { (name, file) ->
                    val clean = if (stripWrapper) name.substringAfter('/', "") else name
                    clean.takeIf { it.isNotBlank() }?.let { it to file }
                }
                val branchName = branch.text.toString().trim().ifBlank { "main" }
                val ref = request("GET", "${baseRepo()}/git/ref/heads/${enc(branchName)}")
                val parentSha = ref.getJSONObject("object").getString("sha")
                val parentCommit = request("GET", "${baseRepo()}/git/commits/$parentSha")
                val baseTreeSha = parentCommit.getJSONObject("tree").getString("sha")
                val treeItems = JSONArray()
                val incomingPaths = projectFiles.map { it.first }.toHashSet()
                if (replaceOnImport) {
                    val oldTree = request("GET", "${baseRepo()}/git/trees/$baseTreeSha?recursive=1").optJSONArray("tree") ?: JSONArray()
                    for (i in 0 until oldTree.length()) {
                        val old = oldTree.getJSONObject(i)
                        val oldPath = old.optString("path")
                        if (old.optString("type") == "blob" && oldPath !in incomingPaths) {
                            treeItems.put(JSONObject().put("path", oldPath)
                                .put("mode", "100644").put("type", "blob").put("sha", JSONObject.NULL))
                        }
                    }
                }
                var uploaded = 0
                val blobPool = Executors.newFixedThreadPool(3)
                try {
                    projectFiles.chunked(3).forEach { batch ->
                        val futures = batch.map { (path, file) ->
                            blobPool.submit(java.util.concurrent.Callable {
                                val bytes = file.readBytes()
                                val blob = request("POST", "${baseRepo()}/git/blobs",
                                    JSONObject().put("content", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
                                        .put("encoding", "base64"))
                                path to blob.getString("sha")
                            })
                        }
                        futures.forEach { future ->
                            val (path, blobSha) = future.get()
                            treeItems.put(JSONObject().put("path", path).put("mode", "100644").put("type", "blob").put("sha", blobSha))
                            uploaded++
                        }
                        status("Archive import: uploaded $uploaded / ${projectFiles.size} files…")
                    }
                } finally { blobPool.shutdownNow() }
                val newTree = request("POST", "${baseRepo()}/git/trees", JSONObject().put("base_tree", baseTreeSha).put("tree", treeItems))
                val commit = request("POST", "${baseRepo()}/git/commits",
                    JSONObject().put("message", if (replaceOnImport) "Replace project from archive" else "Import project from archive")
                        .put("tree", newTree.getString("sha")).put("parents", JSONArray().put(parentSha)))
                request("PATCH", "${baseRepo()}/git/refs/heads/${enc(branchName)}", JSONObject().put("sha", commit.getString("sha")).put("force", false))
                replaceOnImport = false
                status("Archive import complete: $uploaded files published in one Git commit")
                loadTree()
            } finally { tempRoot.deleteRecursively() }
        } else if (requestCode == 4102) runTask("Exporting repository ZIP…") {
            val output = contentResolver.openOutputStream(uri) ?: throw Exception("Cannot open destination")
            java.util.zip.ZipOutputStream(output).use { zip ->
                for (i in 0 until treeData.length()) {
                    val item = treeData.getJSONObject(i)
                    if (item.optString("type") != "blob") continue
                    val path = item.getString("path")
                    val obj = request("GET","${baseRepo()}/contents/${path.split("/").joinToString("/") { enc(it) }}?ref=${enc(branch.text.toString())}")
                    val bytes = android.util.Base64.decode(obj.getString("content").replace("\\n",""),android.util.Base64.DEFAULT)
                    zip.putNextEntry(java.util.zip.ZipEntry(path)); zip.write(bytes); zip.closeEntry()
                }
            }
            status("Project ZIP exported")
        }
    }
    private fun confirm(message: String, action: () -> Unit) {
        android.app.AlertDialog.Builder(this).setMessage(message).setNegativeButton("Cancel",null)
            .setPositiveButton("Continue") { _, _ -> action() }.show()
    }
    private fun findText() = prompt("Find", "Text to find") { q ->
        if (q.isNotEmpty()) {
            val at = editor.text.indexOf(q, maxOf(0, editor.selectionStart))
            val pos = if (at >= 0) at else editor.text.indexOf(q)
            if (pos >= 0) editor.setSelection(pos,pos+q.length) else status("Text not found")
        }
    }
    private fun replaceAll() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20,5,20,5) }
        val find = EditText(this).apply { hint = "Find" }; val replacement = EditText(this).apply { hint = "Replace with" }
        box.addView(find); box.addView(replacement)
        android.app.AlertDialog.Builder(this).setTitle("Replace all").setView(box)
            .setNegativeButton("Cancel",null).setPositiveButton("Replace") { _, _ ->
                val q=find.text.toString(); if(q.isNotEmpty()) editor.setText(editor.text.toString().replace(q,replacement.text.toString()))
            }.show()
    }
    private fun addRepeatArrow(parent: LinearLayout, label: String, action: () -> Unit) {
        val b = button(label, action).apply {
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(27)).apply {
                setMargins(dp(1), dp(1), dp(1), dp(1))
            }
            alpha = 0.72f
            textSize = 16f
            isLongClickable = false
        }
        val handler = android.os.Handler(mainLooper)
        var repeating = false
        val repeat = object : Runnable {
            override fun run() {
                if (!repeating || !b.isPressed) return
                action()
                handler.postDelayed(this, 75)
            }
        }
        b.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    repeating = true
                    view.isPressed = true
                    action()
                    handler.removeCallbacks(repeat)
                    handler.postDelayed(repeat, 300)
                    true
                }
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> {
                    repeating = false
                    view.isPressed = false
                    handler.removeCallbacks(repeat)
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> true
                else -> true
            }
        }
        parent.addView(b)
    }

    private fun deleteGeneralSelection() {
        val start = editor.selectionStart
        val end = editor.selectionEnd
        if (start >= 0 && end > start) {
            editor.text.delete(start, end)
            status("Selected text deleted; press Commit to save the file")
            return
        }

        val targets = (selectedPaths.toList() + listOf(selectedPath).filter { it.isNotBlank() })
            .map { it.trim('/') }.filter { it.isNotBlank() }.distinct()
        if (targets.isEmpty()) {
            status("Select one or more files or folders in the repository list first")
            return
        }

        confirm("Permanently delete the selected file(s)/folder contents from this repository? This cannot be undone.") {
            runTask("Deleting selected repository items…") {
                val filesToDelete = linkedSetOf<String>()
                for (i in 0 until treeData.length()) {
                    val item = treeData.getJSONObject(i)
                    if (item.optString("type") != "blob") continue
                    val path = item.optString("path")
                    if (targets.any { path == it || path.startsWith("$it/") }) {
                        filesToDelete.add(path)
                    }
                }

                if (filesToDelete.isEmpty()) {
                    throw Exception("No files were found under the selected item(s). Refresh the repository list and try again.")
                }

                var deleted = 0
                filesToDelete.sortedByDescending { it.count { c -> c == '/' } }.forEach { path ->
                    val encoded = path.split("/").joinToString("/") { enc(it) }
                    // Fetch the current file object immediately before DELETE. Cached tree SHAs
                    // can become stale after another deletion or a change made on GitHub.
                    val latest = request(
                        "GET",
                        "${baseRepo()}/contents/$encoded?ref=${enc(branch.text.toString())}"
                    )
                    val sha = latest.optString("sha").takeIf { it.isNotBlank() }
                        ?: throw Exception("GitHub did not return a current SHA for $path")
                    request(
                        "DELETE",
                        "${baseRepo()}/contents/$encoded",
                        JSONObject()
                            .put("message", "Delete $path")
                            .put("branch", branch.text.toString())
                            .put("sha", sha)
                    )
                    deleted++
                }

                selectedPaths.clear()
                selectedPath = ""
                selectedManagerFolder = ""
                currentPath = ""
                currentFile = null
                currentSha = null
                runOnUiThread {
                    pathLabel.text = "No file selected"
                    editor.text.clear()
                }
                status("Deleted $deleted file(s). Refreshing repository…")
                loadTree()
            }
        }
    }

    private fun showRepositorySearchDialog() {
        val queryField = EditText(this).apply {
            hint = "Repository name, owner, language or description"
            isSingleLine = true
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val resultsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val resultsScroll = ScrollView(this).apply {
            addView(resultsBox)
            layoutParams = LinearLayout.LayoutParams(-1, dp(300))
        }
        val dialogContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(4))
            addView(queryField)
            addView(resultsScroll)
        }
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Search repositories")
            .setView(dialogContent)
            .setNegativeButton("Close", null)
            .create()

        fun renderMatches() {
            resultsBox.removeAllViews()
            val query = queryField.text.toString().trim().lowercase()
            val matches = (0 until cachedRepositories.length()).mapNotNull { cachedRepositories.optJSONObject(it) }
                .filter { item ->
                    query.isBlank() ||
                    item.optString("full_name").lowercase().contains(query) ||
                    item.optString("name").lowercase().contains(query) ||
                    item.optString("description").lowercase().contains(query) ||
                    item.optString("language").lowercase().contains(query) ||
                    item.optJSONArray("topics")?.let { topics ->
                        (0 until topics.length()).any { topics.optString(it).lowercase().contains(query) }
                    } == true
                }
                .take(100)
            if (matches.isEmpty()) {
                resultsBox.addView(TextView(this).apply {
                    text = if (cachedRepositories.length() == 0) "No repository list loaded. Connect to GitHub first." else "No matching repositories."
                    setPadding(dp(8), dp(12), dp(8), dp(12))
                })
            }
            matches.forEach { item ->
                val fullName = item.optString("full_name")
                resultsBox.addView(button(fullName) {
                    owner.setText(item.optString("owner").let { item.optJSONObject("owner")?.optString("login").orEmpty() })
                    repo.setText(item.optString("name"))
                    branch.setText(item.optString("default_branch").ifBlank { "main" })
                    currentPath = ""
                    dialog.dismiss()
                    loadTree()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(-1, dp(48)).apply {
                        setMargins(dp(2), dp(2), dp(2), dp(2))
                    }
                    gravity = Gravity.CENTER_VERTICAL
                })
            }
        }

        queryField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { renderMatches() }
            override fun afterTextChanged(s: Editable?) {}
        })
        dialog.setOnShowListener { renderMatches() }
        dialog.show()
        if (cachedRepositories.length() == 0) {
            activeToken = token.text.toString().trim()
            if (activeToken.isBlank()) {
                status("Enter your GitHub token and tap Connect / Verify first")
            } else {
                runTask("Loading repositories for search…") {
                    cachedRepositories = fetchAllRepositories()
                    runOnUiThread { if (dialog.isShowing) renderMatches() }
                }
            }
        }
    }

    private fun createRepositoryDialog() {
        if (token.text.toString().trim().isBlank()) {
            status("Enter and verify a GitHub token before creating a repository")
            return
        }
        val name = EditText(this).apply { hint = "Repository name"; isSingleLine = true }
        val description = EditText(this).apply { hint = "Description (optional)" }
        val mainBranch = CheckBox(this).apply { text = "main"; isChecked = true }
        val masterBranch = CheckBox(this).apply { text = "master" }
        // Two checkbox-style choices with radio-button behavior: exactly one branch is selected.
        mainBranch.setOnCheckedChangeListener { _, checked ->
            if (checked) masterBranch.isChecked = false
            else if (!masterBranch.isChecked) mainBranch.isChecked = true
        }
        masterBranch.setOnCheckedChangeListener { _, checked ->
            if (checked) mainBranch.isChecked = false
            else if (!mainBranch.isChecked) masterBranch.isChecked = true
        }
        val branchChoices = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(mainBranch)
            addView(masterBranch)
        }
        val privateRepo = CheckBox(this).apply { text = "Private repository"; isChecked = true }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(name); addView(description)
            addView(TextView(this@MainActivity).apply { text = "Initial branch"; textSize = 14f })
            addView(branchChoices)
            addView(privateRepo)
        }
        android.app.AlertDialog.Builder(this).setTitle("New GitHub Repository").setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Create") { _, _ ->
                val repoName = name.text.toString().trim()
                val branchName = if (masterBranch.isChecked) "master" else "main"
                if (repoName.isBlank() || !repoName.matches(Regex("[A-Za-z0-9_.-]+"))) {
                    status("Enter a valid repository name using letters, numbers, dot, dash, or underscore")
                    return@setPositiveButton
                }
                activeToken = token.text.toString().trim()
                runTask("Creating GitHub repository $repoName…") {
                    val created = request("POST", "/user/repos",
                        JSONObject().put("name", repoName)
                            .put("description", description.text.toString().trim())
                            .put("private", privateRepo.isChecked)
                            .put("auto_init", true))
                    val fullName = created.optString("full_name")
                    val createdOwner = created.optJSONObject("owner")?.optString("login").orEmpty()
                    val createdName = created.optString("name", repoName)
                    var actualBranch = created.optString("default_branch").ifBlank { "main" }
                    if (!branchName.equals(actualBranch, ignoreCase = true)) {
                        request("POST", "/repos/${enc(createdOwner)}/${enc(createdName)}/branches/${enc(actualBranch)}/rename",
                            JSONObject().put("new_name", branchName))
                        actualBranch = branchName
                    }
                    runOnUiThread {
                        owner.setText(createdOwner)
                        repo.setText(createdName)
                        branch.setText(actualBranch)
                        currentPath = ""; currentFile = null; currentSha = null
                        selectedPath = ""; selectedPaths.clear()
                        pathLabel.text = "No file selected"; editor.text.clear()
                        status("Created $fullName • opening repository manager")
                        loadTree()
                    }
                }
            }.show()
    }

    private fun fetchAllRepositories(): JSONArray {
        val result = JSONArray()
        var page = 1
        while (true) {
            val conn = URL("https://api.github.com/user/repos?per_page=100&sort=updated&page=$page").openConnection() as HttpURLConnection
            val response = try {
                conn.requestMethod = "GET"
                conn.connectTimeout = 20000
                conn.readTimeout = 30000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                conn.setRequestProperty("Authorization", "Bearer $activeToken")
                conn.setRequestProperty("User-Agent", "AndroidGitHubTransfer")
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) throw Exception("GitHub HTTP $code: $body")
                JSONArray(body)
            } finally { conn.disconnect() }
            for (i in 0 until response.length()) result.put(response.getJSONObject(i))
            if (response.length() < 100) break
            page++
        }
        return result
    }

    private fun toggleAllRepositories() {
        allRepositoriesExpanded = !allRepositoriesExpanded
        allRepositoriesPanel.visibility = if (allRepositoriesExpanded) View.VISIBLE else View.GONE
        allReposToggle.text = if (allRepositoriesExpanded) "ALL REPOSITORIES  ▲" else "ALL REPOSITORIES  ▼"
        if (allRepositoriesExpanded && cachedRepositories.length() == 0) loadAllRepositoriesIntoPanel()
    }

    private fun showAllRepositories() {
        allRepositoriesExpanded = true
        allRepositoriesPanel.visibility = View.VISIBLE
        allReposToggle.text = "ALL REPOSITORIES  ▲"
        loadAllRepositoriesIntoPanel()
    }

    private fun loadAllRepositoriesIntoPanel() {
        activeToken = token.text.toString().trim()
        if (activeToken.isBlank()) { status("Enter your GitHub token and tap Connect / Verify first"); return }
        runTask("Loading all repositories…") {
            cachedRepositories = fetchAllRepositories()
            runOnUiThread { renderAllRepositoriesPanel() }
        }
    }

    private fun renderAllRepositoriesPanel() {
        allRepositoriesList.removeAllViews()
        val filtered = (0 until cachedRepositories.length()).map { cachedRepositories.getJSONObject(it) }
            .filter { !showBookmarksOnly || bookmarkedRepositories.contains(it.optString("full_name")) }
        val comparator = when (repositorySortKey) {
            "Work type (topics)" -> compareBy<JSONObject> { it.optJSONArray("topics")?.let { a -> (0 until a.length()).joinToString(",") { n -> a.optString(n) } }?.lowercase().orEmpty() }
            "Output type (language)" -> compareBy<JSONObject> { it.optString("language").lowercase() }
            "Name" -> compareBy<JSONObject> { it.optString("full_name").lowercase() }
            "Size" -> compareBy<JSONObject> { it.optLong("size", 0L) }
            else -> compareBy<JSONObject> { it.optString("pushed_at") }
        }
        val orderedComparator = if (repositorySortDescending) comparator.reversed() else comparator
        val repositoryItems = filtered.sortedWith(
            compareBy<JSONObject> { if (bookmarkedRepositories.contains(it.optString("full_name"))) 0 else 1 }
                .then(orderedComparator)
        )
        for ((i, item) in repositoryItems.withIndex()) {
            val fullName = item.optString("full_name")
            val language = item.optString("language").ifBlank { "Unspecified" }
            val topics = item.optJSONArray("topics")?.let { a -> (0 until a.length()).joinToString(", ") { n -> a.optString(n) } }.orEmpty().ifBlank { "Unspecified" }
            val privateRepo = item.optBoolean("private")
            val description = item.optString("description")
            val icon = when {
                language.contains("kotlin", true) || language.contains("java", true) -> "🤖"
                language.contains("javascript", true) || language.contains("typescript", true) || language.contains("html", true) || language.contains("css", true) -> "🌐"
                language.contains("python", true) || language.contains("rust", true) || language.contains("go", true) || language.contains("c++", true) -> "🛠️"
                language.contains("markdown", true) -> "📚"
                else -> "📦"
            }
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(5), dp(8), dp(5)); setBackgroundColor(if (i % 2 == 0) Color.WHITE else Color.rgb(243, 246, 250)) }
            val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val check = CheckBox(this).apply {
                minWidth = dp(52); minHeight = dp(52); buttonTintList = android.content.res.ColorStateList.valueOf(Color.rgb(35, 105, 190)); setPadding(dp(5), dp(5), dp(8), dp(5))
                setOnCheckedChangeListener { _, checked -> if (checked) selectedRepositoryNames.add(fullName) else selectedRepositoryNames.remove(fullName) }
                isChecked = selectedRepositoryNames.contains(fullName)
            }
            titleRow.addView(check)
            val bookmark = Button(this).apply {
                text = if (bookmarkedRepositories.contains(fullName)) "★" else "☆"; textSize = 20f; minWidth = dp(42); minHeight = dp(44); setPadding(0,0,0,0)
                setTextColor(Color.rgb(190,135,20)); setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.TRANSPARENT))
                setOnClickListener {
                    if (bookmarkedRepositories.contains(fullName)) { bookmarkedRepositories.remove(fullName); text = "☆"; status("Bookmark removed: $fullName") }
                    else { bookmarkedRepositories.add(fullName); text = "★"; status("Bookmarked: $fullName") }
                    saveBookmarks()
                    if (showBookmarksOnly && !bookmarkedRepositories.contains(fullName)) { card.visibility = View.GONE; selectedRepositoryNames.remove(fullName) }
                }
            }
            titleRow.addView(bookmark)
            val nameView = TextView(this).apply {
                text = fullName; textSize = 14f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.rgb(25,38,82)); gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
                setOnLongClickListener {
                    val parts = fullName.split("/", limit=2)
                    if (parts.size == 2) { owner.setText(parts[0]); repo.setText(parts[1]); branch.setText(item.optString("default_branch").ifBlank { "main" }); currentPath=""; selectedManagerFolder=""; currentFile=null; currentSha=null; pathLabel.text="No file selected"; editor.text.clear(); allRepositoriesExpanded=false; allRepositoriesPanel.visibility=View.GONE; allReposToggle.text="ALL REPOSITORIES  ▼"; mainScroll.post { mainScroll.smoothScrollTo(0,0) }; loadTree(); status("Opened $fullName in repository manager") }
                    true
                }
            }
            titleRow.addView(nameView)
            titleRow.addView(TextView(this).apply { text=icon; textSize=20f; gravity=Gravity.CENTER; contentDescription="Project type: $language"; layoutParams=LinearLayout.LayoutParams(dp(38),dp(40)) })
            titleRow.addView(TextView(this).apply { text=if(privateRepo) "🔒" else "🌍"; textSize=16f })
            card.addView(titleRow)
            card.addView(TextView(this).apply {
                val sizeKb = item.optLong("size",0L)
                val date = item.optString("pushed_at").ifBlank { "Unknown date" }.replace("T"," ").removeSuffix("Z")
                text = "Work: $topics  •  Output: $language  •  Size: ${sizeKb} KB  •  Updated: $date" + if(description.isBlank()) "" else "\n$description"
                textSize=10f; setTextColor(Color.DKGRAY); setPadding(dp(60),0,0,dp(4))
            })
            val manageRow = row(card)
            manageRow.addView(button("RENAME") { renameRepositoryDialog(fullName) })
            manageRow.addView(button("BRANCHES") { manageBranchesDialog(fullName, item.optString("default_branch").ifBlank { "main" }) })
            allRepositoriesList.addView(card)
            allRepositoriesList.addView(View(this).apply { setBackgroundColor(Color.LTGRAY); layoutParams=LinearLayout.LayoutParams(-1,dp(1)) })
        }
        val visibleCount=repositoryItems.size
        status(if(showBookmarksOnly) "Showing $visibleCount bookmarked repositories • Sort: $repositorySortKey" else "Loaded ${cachedRepositories.length()} repositories • $visibleCount shown • Sort: $repositorySortKey")
    }

    private fun renameRepositoryDialog(fullName: String) {
        val parts=fullName.split("/",limit=2); if(parts.size!=2) return
        val input=EditText(this).apply { setText(parts[1]); isSingleLine=true; hint="New repository name" }
        android.app.AlertDialog.Builder(this).setTitle("Rename $fullName").setView(input).setNegativeButton("Cancel",null)
            .setPositiveButton("Rename") { _,_ ->
                val newName=input.text.toString().trim()
                if(!newName.matches(Regex("[A-Za-z0-9_.-]+"))) { status("Invalid repository name"); return@setPositiveButton }
                runTask("Renaming repository…") {
                    val updated=request("PATCH","/repos/${enc(parts[0])}/${enc(parts[1])}",JSONObject().put("name",newName))
                    val newFull=updated.optString("full_name","${parts[0]}/$newName")
                    runOnUiThread {
                        if(bookmarkedRepositories.remove(fullName)) bookmarkedRepositories.add(newFull)
                        saveBookmarks(); if(selectedRepositoryNames.remove(fullName)) selectedRepositoryNames.add(newFull)
                        if(repo.text.toString().equals(parts[1],true) && owner.text.toString().equals(parts[0],true)) repo.setText(newName)
                        status("Repository renamed to $newFull"); loadAllRepositoriesIntoPanel()
                    }
                }
            }.show()
    }

    private fun manageBranchesDialog(fullName: String, defaultBranch: String) {
        val parts=fullName.split("/",limit=2); if(parts.size!=2) return
        runTask("Loading branches for $fullName…") {
            val arr=requestArray("/repos/${enc(parts[0])}/${enc(parts[1])}/branches?per_page=100")
            val names=(0 until arr.length()).map { arr.getJSONObject(it).optString("name") }.filter { it.isNotBlank() }
            runOnUiThread {
                val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(16),dp(8),dp(16),0) }
                val spinner=Spinner(this).apply { adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,names.ifEmpty { listOf("No branches") }) }
                val newBranch=EditText(this).apply { hint="New branch name"; isSingleLine=true }
                box.addView(TextView(this).apply { text="Default branch: $defaultBranch" }); box.addView(spinner); box.addView(newBranch)
                val dialog=android.app.AlertDialog.Builder(this).setTitle("Branches • $fullName").setView(box).setNegativeButton("Close",null).create()
                dialog.setButton(-1,"CREATE") { _,_ ->
                    val target=newBranch.text.toString().trim()
                    if(!target.matches(Regex("[A-Za-z0-9._/-]+"))) { status("Enter a valid branch name"); return@setButton }
                    runTask("Creating branch $target…") {
                        val ref=request("GET","/repos/${enc(parts[0])}/${enc(parts[1])}/git/ref/heads/${enc(defaultBranch)}")
                        request("POST","/repos/${enc(parts[0])}/${enc(parts[1])}/git/refs",JSONObject().put("ref","refs/heads/$target").put("sha",ref.getJSONObject("object").getString("sha")))
                        status("Created branch $target"); manageBranchesDialog(fullName,defaultBranch)
                    }
                }
                dialog.setButton(-2,"RENAME") { _,_ ->
                    val old=spinner.selectedItem?.toString().orEmpty(); val target=newBranch.text.toString().trim()
                    if(old.isBlank() || old=="No branches" || old==defaultBranch) { status("Select a non-default branch to rename"); return@setButton }
                    if(!target.matches(Regex("[A-Za-z0-9._/-]+"))) { status("Enter a valid new branch name"); return@setButton }
                    runTask("Renaming branch $old…") { request("POST","/repos/${enc(parts[0])}/${enc(parts[1])}/branches/${enc(old)}/rename",JSONObject().put("new_name",target)); status("Renamed branch $old to $target"); manageBranchesDialog(fullName,defaultBranch) }
                }
                dialog.setButton(-3,"DELETE") { _,_ ->
                    val selected=spinner.selectedItem?.toString().orEmpty()
                    if(selected.isBlank() || selected=="No branches" || selected==defaultBranch) { status("The default branch cannot be deleted here"); return@setButton }
                    android.app.AlertDialog.Builder(this).setTitle("Delete branch?").setMessage("Permanently delete branch $selected?").setNegativeButton("Cancel",null).setPositiveButton("Delete") { _,_ ->
                        runTask("Deleting branch $selected…") { request("DELETE","/repos/${enc(parts[0])}/${enc(parts[1])}/git/refs/heads/${enc(selected)}"); status("Deleted branch $selected"); manageBranchesDialog(fullName,defaultBranch) }
                    }.show()
                }
                dialog.show()
            }
        }
    }

    private fun requestArray(path: String): JSONArray {
        val conn=(URL("https://api.github.com$path").openConnection() as HttpURLConnection)
        try {
            conn.requestMethod="GET"; conn.connectTimeout=20000; conn.readTimeout=30000
            conn.setRequestProperty("Accept","application/vnd.github+json"); conn.setRequestProperty("X-GitHub-Api-Version","2022-11-28"); conn.setRequestProperty("Authorization","Bearer $activeToken"); conn.setRequestProperty("User-Agent","AndroidGitHubTransfer")
            val code=conn.responseCode; val body=(if(code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if(code !in 200..299) throw Exception("GitHub HTTP $code: $body")
            return JSONArray(body)
        } finally { conn.disconnect() }
    }

    private fun saveAllRepositoriesAsTxt() {
        if (cachedRepositories.length() == 0) { status("Load all repositories first"); return }
        val create = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "all-repositories.txt")
        }
        startActivityForResult(create, CREATE_ALL_REPOSITORIES_TXT)
    }

    private fun writeAllRepositoriesTxt(uri: Uri) {
        runTask("Saving all repositories list…") {
            val content = buildString {
                appendLine("GitHub repositories • AndroidGitHubTransfer")
                appendLine("Total: ${cachedRepositories.length()}")
                appendLine()
                for (i in 0 until cachedRepositories.length()) {
                    val item = cachedRepositories.getJSONObject(i)
                    appendLine("${item.optString("full_name")}\t${if (item.optBoolean("private")) "Private" else "Public"}\t${item.optString("language")}\t${item.optString("default_branch")}")
                }
            }
            contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(content) }
                ?: throw Exception("Could not open the selected text file")
            status("Saved ${cachedRepositories.length()} repositories to TXT")
        }
    }

    private fun deleteSelectedRepositoriesFromPanel() {
        activeToken = token.text.toString().trim()
        if (activeToken.isBlank()) { status("Enter your GitHub token before deleting repositories"); return }
        val chosen = selectedRepositoryNames.toList()
        if (chosen.isEmpty()) { status("Select repositories using the large checkboxes first"); return }
        val input = EditText(this).apply { hint = "Type DELETE to confirm"; isSingleLine = true }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0)
            addView(TextView(this@MainActivity).apply { text = "Permanently delete ${chosen.size} repositories? This cannot be undone."; textSize = 14f })
            addView(input)
        }
        val dialog = android.app.AlertDialog.Builder(this).setTitle("Confirm bulk deletion").setView(box)
            .setNegativeButton("Cancel", null).setPositiveButton("Permanently Delete") { _, _ ->
                // The action is enabled only after the exact confirmation word has been entered.
                if (input.text.toString() != "DELETE") { status("Deletion cancelled: type DELETE exactly to confirm"); return@setPositiveButton }
                runTask("Deleting ${chosen.size} repositories…") {
                    activeToken = token.text.toString().trim()
                    var deleted = 0
                    val failures = mutableListOf<String>()
                    chosen.forEach { fullName ->
                        try {
                            val parts = fullName.split("/", limit = 2)
                            if (parts.size != 2) throw Exception("Invalid repository name")
                            val path = "/repos/${enc(parts[0])}/${enc(parts[1])}"
                            val info = request("GET", path)
                            if (!info.optString("full_name", fullName).equals(fullName, true)) throw Exception("Repository identity mismatch")
                            request("DELETE", path); deleted++
                        } catch (e: Exception) { failures.add("$fullName: ${e.message}") }
                    }
                    runOnUiThread {
                        selectedRepositoryNames.clear()
                        status("Bulk deletion complete: $deleted/${chosen.size}; failures: ${failures.size}")
                        loadAllRepositoriesIntoPanel()
                    }
                }
            }.create()
        dialog.setOnShowListener {
            val deleteButton = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            deleteButton.isEnabled = input.text.toString() == "DELETE"
            input.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    deleteButton.isEnabled = s?.toString() == "DELETE"
                }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
        }
        dialog.show()
    }

    private fun moveCursor(lines: Int, cols: Int) {
        editor.requestFocus()
        val value = editor.text.toString()
        val cursor = editor.selectionStart.coerceAtLeast(0).coerceAtMost(value.length)
        if (cols != 0) {
            editor.setSelection((cursor + cols).coerceIn(0, value.length))
            return
        }
        val lineStart = value.lastIndexOf('\n', (cursor - 1).coerceAtLeast(0)).let { if (cursor == 0 || it < 0) 0 else it + 1 }
        val lineEnd = value.indexOf('\n', cursor).let { if (it < 0) value.length else it }
        val column = cursor - lineStart
        val starts = mutableListOf(0)
        value.forEachIndexed { index, char -> if (char == '\n') starts.add(index + 1) }
        val currentLine = starts.indexOf(lineStart).coerceAtLeast(0)
        val targetLine = (currentLine + lines).coerceIn(0, starts.lastIndex)
        val targetStart = starts[targetLine]
        val targetEnd = value.indexOf('\n', targetStart).let { if (it < 0) value.length else it }
        editor.setSelection((targetStart + column.coerceAtMost(targetEnd - targetStart)).coerceIn(0, value.length))
    }
    private fun toggleFullscreen(content: LinearLayout) {
        fullscreen = !fullscreen
        if (fullscreen) {
            mainScroll.post { mainScroll.smoothScrollTo(0, editorPanel.top) }
            editorPanel.findViewWithTag<View>("editorTextScroll")?.let { it.layoutParams.height = dp(560); it.requestLayout() }
        } else {
            editorPanel.findViewWithTag<View>("editorTextScroll")?.let { it.layoutParams.height = dp(340); it.requestLayout() }
        }
        status(if (fullscreen) "Editor expanded inside the main page scroll" else "Editor returned to normal height")
    }
    private fun colorize() {
        val editable = editor.text ?: return
        val value = editable.toString()
        val selectionStart = editor.selectionStart
        val selectionEnd = editor.selectionEnd
        editable.clearSpans()
        fun paint(regex: Regex, color: Int) {
            regex.findAll(value).forEach { match ->
                editable.setSpan(android.text.style.ForegroundColorSpan(color), match.range.first,
                    match.range.last + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        paint(Regex("\\b(package|import|class|interface|object|enum|fun|val|var|const|lateinit|private|public|protected|internal|override|return|if|else|when|for|while|try|catch|throw|new|this|super|true|false|null)\\b"),
            Color.rgb(25, 90, 190))
        paint(Regex("\\b(String|Int|Long|Float|Double|Boolean|Unit|Any|List|MutableList|Map|Set|JSONArray|JSONObject|Activity|View|EditText|TextView)\\b"),
            Color.rgb(125, 55, 165))
        paint(Regex("\"([^\"\\\\]|\\\\.)*\"|'([^'\\\\]|\\\\.)*'"), Color.rgb(170, 75, 35))
        paint(Regex("\\b[0-9]+(\\.[0-9]+)?\\b"), Color.rgb(20, 135, 115))
        paint(Regex("//[^\\n]*"), Color.GRAY)
        if (selectionStart >= 0 && selectionEnd >= 0 && selectionEnd <= editable.length) {
            editor.setSelection(selectionStart, selectionEnd)
        }
    }
    private fun runTask(label: String, task: () -> Unit) {
        status(label)
        worker.execute {
            try { task() } catch(e:Exception) {
                if (label.startsWith("Checking GitHub Actions")) {
                    greenBuildExportState = "failure"
                    runOnUiThread {
                        if (::greenBuildButton.isInitialized) {
                            greenBuildButton.setTextColor(Color.RED)
                            greenBuildButton.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(255, 220, 220)))
                        }
                    }
                }
                status("Error: ${e.message ?: "unknown error"}")
            }
        }
    }
    override fun onDestroy() { worker.shutdown(); super.onDestroy() }
}
