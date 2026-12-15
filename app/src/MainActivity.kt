package com.androidgithubtransfer

import android.app.Activity
import android.os.Bundle
import android.content.Intent
import android.net.Uri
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
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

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
    private lateinit var pathLabel: TextView
    private var currentPath = ""
    private var currentSha: String? = null
    private var currentFile: String? = null
    private var treeData = JSONArray()
    private var fullscreen = false
    private var activeToken = ""
    private var replaceOnImport = false
    private lateinit var subTree: LinearLayout
    private var selectedManagerFolder = ""
    private var restoringState = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        buildUi()
        restoreSession()
    }

    private fun saveSession() {
        getSharedPreferences("github_session", MODE_PRIVATE).edit()
            .putString("token", token.text.toString())
            .putInt("tokenKind", tokenKind.selectedItemPosition)
            .putString("tokenNote", noteField.text.toString())
            .putString("owner", owner.text.toString())
            .putString("repo", repo.text.toString())
            .putString("branch", branch.text.toString())
            .apply()
    }

    private fun restoreSession() {
        val prefs = getSharedPreferences("github_session", MODE_PRIVATE)
        restoringState = true
        token.setText(prefs.getString("token", ""))
        tokenKind.setSelection(prefs.getInt("tokenKind", 0).coerceIn(0, 1))
        noteField.setText(prefs.getString("tokenNote", ""))
        owner.setText(prefs.getString("owner", ""))
        repo.setText(prefs.getString("repo", ""))
        branch.setText(prefs.getString("branch", "main"))
        activeToken = token.text.toString().trim()
        restoringState = false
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
        editorPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(editorPanel, LinearLayout.LayoutParams(-1, 0, 1f))
        status = TextView(this).apply { text = "Ready • AndroidGitHubTransfer"; textSize = 12f; setTextColor(Color.DKGRAY) }
        page.addView(status)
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
        allReposRow.addView(button("ALL REPOSITORIES") { showAllRepositories() }.apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(48)).apply {
                setMargins(dp(2), dp(3), dp(2), dp(5))
            }
        })
        // One horizontally scrollable toolbar keeps project actions aligned in one row.
        val actions = horizontalButtonStrip(content)
        actions.addView(button("Import Project") { importProject() })
        actions.addView(button("Export Project") { exportProject() })
        actions.addView(button("Delete Repository") { deleteProject() })
        actions.addView(button("Delete Repositories (Bulk)") { chooseRepositoriesForDeletion() })
        actions.addView(button("Replace This Project") { replaceProject() }.apply {
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(255, 244, 190)))
            setTextColor(Color.rgb(55, 48, 25))
        })
        actions.addView(button("Commit") { commitChanges() }.apply {
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(76, 175, 80)))
            setTextColor(Color.WHITE)
        })
        actions.addView(button("Move") { moveItem() })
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
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            isSmoothScrollingEnabled = true
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            setBackgroundColor(Color.WHITE)
        }
        editorScroll.addView(editor, ViewGroup.LayoutParams(-1, -2))
        editorPanel.addView(editorScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { colorize() }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun TextView.textStyleBold() { setTypeface(typeface, Typeface.BOLD) }
    private fun status(s: String) {
        runOnUiThread {
            if (s.startsWith("Error:", ignoreCase = true)) {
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
        drawTree()
    }
    private val CREATE_REPOSITORY_LIST_TXT = 4107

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

    private fun drawTree(): Unit {
        runOnUiThread {
            tree.removeAllViews()
            subTree.removeAllViews()
            val prefix = if (currentPath.isBlank()) "" else "$currentPath/"
            val dirs = linkedSetOf<String>()
            val files = mutableListOf<String>()
            for (i in 0 until treeData.length()) {
                val item = treeData.getJSONObject(i)
                val path = item.optString("path")
                if (!path.startsWith(prefix) || path == currentPath) continue
                val rest = path.removePrefix(prefix)
                if (rest.contains("/")) dirs.add(rest.substringBefore("/"))
                else if (item.optString("type") == "blob") files.add(path)
                else dirs.add(rest)
            }

            tree.addView(TextView(this).apply {
                text = "MAIN • ${if (currentPath.isBlank()) "Repository root" else currentPath}"
                textSize = 12f; setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.rgb(35, 70, 125))
            })
            dirs.sorted().forEach { dir ->
                val full = if (currentPath.isBlank()) dir else "$currentPath/$dir"
                val itemRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                val check = CheckBox(this).apply {
                    buttonTintList = android.content.res.ColorStateList.valueOf(Color.rgb(40, 100, 180))
                    scaleX = 1.35f; scaleY = 1.35f
                    isChecked = selectedPaths.contains(full) || selectedPaths.any { it.startsWith("$full/") }
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) {
                            selectedPaths.add(full)
                            for (i in 0 until treeData.length()) {
                                val p = treeData.getJSONObject(i).optString("path")
                                if (p.startsWith("$full/")) selectedPaths.add(p)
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
            files.sorted().forEach { path ->
                val itemRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                val check = CheckBox(this).apply {
                    buttonTintList = android.content.res.ColorStateList.valueOf(Color.rgb(40, 100, 180))
                    scaleX = 1.35f; scaleY = 1.35f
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
                val subPrefix = "$selectedManagerFolder/"
                for (i in 0 until treeData.length()) {
                    val item = treeData.getJSONObject(i)
                    val path = item.optString("path")
                    if (!path.startsWith(subPrefix)) continue
                    val rest = path.removePrefix(subPrefix)
                    if (rest.contains("/")) continue
                    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    val check = CheckBox(this).apply {
                        scaleX = 1.35f; scaleY = 1.35f
                        isChecked = selectedPaths.contains(path)
                        setOnCheckedChangeListener { _, checked -> if (checked) selectedPaths.add(path) else selectedPaths.remove(path) }
                    }
                    val icon = TextView(this).apply {
                        text = if (item.optString("type") == "tree") "📁" else "📄"
                        textSize = 45f; gravity = Gravity.CENTER
                        layoutParams = LinearLayout.LayoutParams(dp(58), dp(60))
                    }
                    val name = TextView(this).apply {
                        text = rest; textSize = 12f; setTextColor(Color.rgb(30, 45, 70))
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
    private fun openFile(path: String) = runTask("Opening $path…") {
        val obj = request("GET", "${baseRepo()}/contents/${path.split("/").joinToString("/") { enc(it) }}?ref=${enc(branch.text.toString())}")
        val content = android.util.Base64.decode(obj.getString("content").replace("\n",""), android.util.Base64.DEFAULT)
        currentFile = path; currentSha = obj.optString("sha")
        runOnUiThread { pathLabel.text = path; editor.setText(String(content, Charsets.UTF_8)); status("Opened $path") }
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
    private fun moveItem() {
        if (selectedPath.isBlank()) { status("Long-press a file or folder first"); return }
        prompt("Move selected item", "new path") { dest ->
            runTask("Moving…") {
                if (selectedPath.endsWith("/")) throw Exception("Folder moves are not supported by GitHub Contents API in this starter")
                val old = request("GET","${baseRepo()}/contents/${selectedPath.split("/").joinToString("/") { enc(it) }}?ref=${enc(branch.text.toString())}")
                val bytes = android.util.Base64.decode(old.getString("content").replace("\n",""),android.util.Base64.DEFAULT)
                putRepositoryFile(dest, bytes, "Move $selectedPath to $dest")
                request("DELETE","${baseRepo()}/contents/${selectedPath.split("/").joinToString("/") { enc(it) }}",
                    JSONObject().put("message","Remove $selectedPath").put("branch",branch.text.toString()).put("sha",old.getString("sha")))
                selectedPath = ""; loadTree()
            }
        }
    }
    private fun pasteItem() { status("Paste: choose a destination after selecting an item; clipboard transfer is planned for the next implementation pass") }
    private fun importProject() { replaceOnImport = false; chooseImportZip() }
    private fun chooseImportZip() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "application/zip"
        }
        startActivityForResult(i, 4101)
    }
    private fun exportProject() {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "application/zip"
            putExtra(Intent.EXTRA_TITLE, "${repo.text}.zip")
        }
        startActivityForResult(i, 4102)
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == CREATE_REPOSITORY_LIST_TXT) {
            if (resultCode == RESULT_OK && data?.data != null) {
                writeRepositoryListTxt(data.data!!)
            } else {
                status("Repository list save cancelled")
            }
            return
        }
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        if (requestCode == 4101) runTask("Importing ZIP project…") {
            if (replaceOnImport) {
                val paths = mutableListOf<Pair<String,String>>()
                for (i in 0 until treeData.length()) {
                    val item = treeData.getJSONObject(i)
                    if (item.optString("type") == "blob") paths.add(item.getString("path") to item.getString("sha"))
                }
                paths.forEach { (path, sha) ->
                    request("DELETE","${baseRepo()}/contents/${path.split("/").joinToString("/") { enc(it) }}",
                        JSONObject().put("message","Remove $path for project replacement").put("branch",branch.text.toString()).put("sha",sha))
                }
            }
            val entries = mutableListOf<Pair<String,ByteArray>>()
            contentResolver.openInputStream(uri)!!.use { input ->
                java.util.zip.ZipInputStream(input).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory && !entry.name.startsWith("/") && !entry.name.split("/").contains("..")) {
                            entries.add(entry.name to zip.readBytes())
                        }
                        zip.closeEntry(); entry = zip.nextEntry
                    }
                }
            }
            if (entries.isEmpty()) throw Exception("ZIP contains no files")
            val projectEntries = normalizeProjectEntries(entries)
            projectEntries.forEach { (path, bytes) ->
                putRepositoryFile(path, bytes, "Import $path")
            }
            replaceOnImport = false
            status("Imported ${projectEntries.size} files into the repository root (extra ZIP wrapper folders removed when detected)")
            loadTree()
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

    private fun showAllRepositories() {
        activeToken = token.text.toString().trim()
        if (activeToken.isBlank()) { status("Enter your GitHub token and tap Connect / Verify first"); return }
        runTask("Loading all repositories…") {
            cachedRepositories = fetchAllRepositories()
            runOnUiThread {
                if (cachedRepositories.length() == 0) { status("No repositories found for this account"); return@runOnUiThread }
                val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                val scroll = ScrollView(this)
                scroll.addView(list)
                for (i in 0 until cachedRepositories.length()) {
                    val item = cachedRepositories.getJSONObject(i)
                    val fullName = item.optString("full_name")
                    val language = item.optString("language").ifBlank { "General" }
                    val privateRepo = item.optBoolean("private")
                    val description = item.optString("description")
                    val icon = when {
                        language.contains("kotlin", true) || language.contains("java", true) -> "🤖"
                        language.contains("javascript", true) || language.contains("typescript", true) || language.contains("html", true) || language.contains("css", true) -> "🌐"
                        language.contains("python", true) || language.contains("rust", true) || language.contains("go", true) || language.contains("c++", true) -> "🛠️"
                        language.contains("markdown", true) -> "📚"
                        else -> "📦"
                    }
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(10), dp(7), dp(10), dp(7))
                        setBackgroundColor(if (i % 2 == 0) Color.WHITE else Color.rgb(243, 246, 250))
                    }
                    val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    titleRow.addView(TextView(this).apply {
                        text = fullName; textSize = 14f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.rgb(25, 38, 82))
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    })
                    titleRow.addView(TextView(this).apply {
                        text = icon; textSize = 20f; gravity = Gravity.CENTER
                        contentDescription = "Project type: $language"
                        layoutParams = LinearLayout.LayoutParams(dp(38), dp(34))
                    })
                    titleRow.addView(TextView(this).apply { text = if (privateRepo) "🔒" else "🌍"; textSize = 16f })
                    card.addView(titleRow)
                    card.addView(TextView(this).apply {
                        text = "$language  •  ${if (privateRepo) "Private" else "Public"}" + if (description.isBlank()) "" else "  •  $description"
                        textSize = 11f; setTextColor(Color.DKGRAY); setPadding(dp(38), 0, 0, 0)
                    })
                    card.setOnClickListener { status("Hold the repository name to open it in the manager") }
                    card.setOnLongClickListener {
                        val parts = fullName.split("/", limit = 2)
                        if (parts.size == 2) {
                            owner.setText(parts[0]); repo.setText(parts[1])
                            branch.setText(item.optString("default_branch").ifBlank { "main" })
                            currentPath = ""; selectedManagerFolder = ""; currentFile = null; currentSha = null
                            pathLabel.text = "No file selected"; editor.text.clear()
                            loadTree()
                            status("Opened $fullName in repository manager")
                        }
                        true
                    }
                    list.addView(card)
                    list.addView(View(this).apply { setBackgroundColor(Color.LTGRAY); layoutParams = LinearLayout.LayoutParams(-1, dp(1)) })
                }
                android.app.AlertDialog.Builder(this)
                    .setTitle("All repositories (${cachedRepositories.length()}) • tap and hold a name to open")
                    .setView(scroll)
                    .setPositiveButton("Close", null)
                    .setNeutralButton("Refresh", null)
                    .show().also { dialog ->
                        dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { showAllRepositories(); dialog.dismiss() }
                    }
                status("Loaded ${cachedRepositories.length()} repositories")
            }
        }
    }

    private fun chooseRepositoriesForDeletion() {
        activeToken = token.text.toString().trim()
        if (activeToken.isBlank()) {
            status("Enter your GitHub token and tap Connect / Verify before bulk deletion")
            return
        }
        runTask("Loading all repositories for bulk selection…") {
            val repoData = fetchAllRepositories()
            val allRepos = mutableListOf<Pair<String, Boolean>>()
            for (i in 0 until repoData.length()) {
                val item = repoData.getJSONObject(i)
                val fullName = item.optString("full_name")
                if (fullName.isNotBlank()) allRepos.add(fullName to item.optBoolean("private"))
            }

            runOnUiThread {
                if (allRepos.isEmpty()) {
                    status("No repositories found in this GitHub account")
                    return@runOnUiThread
                }
                val labels = allRepos.map { (name, privateRepo) ->
                    "$name  •  ${if (privateRepo) "Private" else "Public"}"
                }.toTypedArray()
                val checked = BooleanArray(labels.size)
                val list = ListView(this).apply {
                    choiceMode = ListView.CHOICE_MODE_MULTIPLE
                    adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_list_item_multiple_choice, labels)
                    for (i in labels.indices) setItemChecked(i, false)
                }
                val selectActions = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(Button(this@MainActivity).apply {
                        text = "Select All"
                        setOnClickListener { for (i in labels.indices) list.setItemChecked(i, true) }
                    })
                    addView(Button(this@MainActivity).apply {
                        text = "Clear"
                        setOnClickListener { for (i in labels.indices) list.setItemChecked(i, false) }
                    })
                }
                val container = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(selectActions)
                    addView(list, LinearLayout.LayoutParams(-1, dp(420)))
                }
                android.app.AlertDialog.Builder(this)
                    .setTitle("Choose repositories to delete (${allRepos.size})")
                    .setView(container)
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Continue") { _, _ ->
                        val chosen = list.checkedItemPositions.let { positions ->
                            (0 until positions.size()).mapNotNull { index ->
                                val position = positions.keyAt(index)
                                if (positions.valueAt(index)) allRepos[position].first else null
                            }
                        }
                        if (chosen.isEmpty()) {
                            status("No repositories selected")
                            return@setPositiveButton
                        }
                        val confirmInput = EditText(this).apply {
                            hint = "Type DELETE to confirm"
                            isSingleLine = true
                        }
                        val confirmBox = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(20), dp(8), dp(20), 0)
                            addView(TextView(this@MainActivity).apply {
                                text = "Permanently delete ${chosen.size} entire repositories? All files, issues, settings and repository history will be removed. This cannot be undone."
                                textSize = 14f
                            })
                            addView(confirmInput)
                        }
                        android.app.AlertDialog.Builder(this)
                            .setTitle("Confirm bulk repository deletion")
                            .setView(confirmBox)
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Permanently Delete") { _, _ ->
                                if (confirmInput.text.toString().trim() != "DELETE") {
                                    status("Bulk deletion cancelled: confirmation text did not match")
                                    return@setPositiveButton
                                }
                                runTask("Deleting ${chosen.size} repositories…") {
                                    activeToken = token.text.toString().trim()
                                    if (activeToken.isBlank()) throw Exception("GitHub token is empty")
                                    var deleted = 0
                                    val failures = mutableListOf<String>()
                                    chosen.forEach { fullName ->
                                        try {
                                            val parts = fullName.split("/", limit = 2)
                                            if (parts.size != 2) throw Exception("Invalid repository name")
                                            val path = "/repos/${enc(parts[0])}/${enc(parts[1])}"
                                            val info = request("GET", path)
                                            if (!info.optString("full_name", fullName).equals(fullName, ignoreCase = true)) {
                                                throw Exception("Repository identity mismatch")
                                            }
                                            request("DELETE", path)
                                            deleted++
                                        } catch (e: Exception) {
                                            failures.add("$fullName: ${e.message ?: "Unknown error"}")
                                        }
                                    }
                                    runOnUiThread {
                                        val summary = buildString {
                                            append("Bulk deletion finished. Deleted: $deleted / ${chosen.size}.")
                                            if (failures.isNotEmpty()) {
                                                append("\nFailed (${failures.size}):\n")
                                                append(failures.take(8).joinToString("\n"))
                                                if (failures.size > 8) append("\n…and ${failures.size - 8} more.")
                                            }
                                        }
                                        status(summary)
                                        android.app.AlertDialog.Builder(this@MainActivity)
                                            .setTitle("Bulk deletion result")
                                            .setMessage(summary)
                                            .setPositiveButton("OK", null)
                                            .show()
                                    }
                                }
                            }
                            .show()
                    }
                    .show()
            }
        }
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
        mainScroll.visibility = if (fullscreen) View.GONE else View.VISIBLE
        editorPanel.layoutParams = LinearLayout.LayoutParams(-1, 0, if (fullscreen) 1f else 1f)
        status(if (fullscreen) "Editor full screen • toolbar remains fixed" else "Full screen closed")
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
        worker.execute { try { task() } catch(e:Exception) { status("Error: ${e.message ?: "unknown error"}") } }
    }
    override fun onDestroy() { worker.shutdown(); super.onDestroy() }
}
