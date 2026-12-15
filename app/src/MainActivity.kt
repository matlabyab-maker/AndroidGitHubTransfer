package com.androidgithubtransfer

import android.app.Activity
import android.os.Bundle
import android.content.Intent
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        buildUi()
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
        panelViews.add(page)
        val scroller = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroller.addView(content)
        page.addView(scroller, LinearLayout.LayoutParams(-1, 0, 1f))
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
        token = field("Paste GitHub token")
        token.inputType = 129
        content.addView(token, LinearLayout.LayoutParams(-1, dp(48)))
        val authRow = row(content)
        authRow.addView(button("Connect / Verify") { verifyToken() })
        authRow.addView(button("Clear Token") { token.text.clear(); activeToken = ""; status("Token cleared from the app session") })

        val repoRow = row(content)
        owner = field("Owner", 1f); repo = field("Repository", 1f); branch = field("Branch", 1f).apply { setText("main") }
        repoRow.addView(owner); repoRow.addView(repo); repoRow.addView(branch)
        // One horizontally scrollable toolbar keeps all repository actions in a single row.
        val actions = horizontalButtonStrip(content)
        actions.addView(button("Import Project") { importProject() })
        actions.addView(button("Export Project") { exportProject() })
        actions.addView(button("Delete This Project") { deleteProject() })
        actions.addView(button("Replace This Project") { replaceProject() })
        actions.addView(button("Commit") { commitChanges() })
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
        val treeScroll = ScrollView(this).apply {
            setBackgroundColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(-1, dp(220))
        }
        tree = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(5), dp(5), dp(5), dp(5)) }
        treeScroll.addView(tree); content.addView(treeScroll)
        val treeActions = row(content)
        treeActions.addView(button("Refresh") { loadTree() })
        treeActions.addView(button("Up") { currentPath = currentPath.substringBeforeLast('/', ""); loadTree() })
        treeActions.addView(button("Open Repository") { currentPath = ""; loadTree() })

        val editTitle = TextView(this).apply { text = "Text editor"; textStyleBold(); textSize = 15f }
        content.addView(editTitle)
        pathLabel = TextView(this).apply { text = "No file selected"; textSize = 12f; setTextColor(Color.DKGRAY) }
        content.addView(pathLabel)
        val tools = horizontalButtonStrip(content)
        tools.addView(button("Find") { findText() })
        tools.addView(button("Replace All") { replaceAll() })
        tools.addView(button("Select All") { editor.selectAll() })
        tools.addView(button("Full Screen") { toggleFullscreen(content) })
        val arrows = row(content)
        addRepeatArrow(arrows, "↑") { moveCursor(-1, 0) }
        addRepeatArrow(arrows, "↓") { moveCursor(1, 0) }
        addRepeatArrow(arrows, "←") { moveCursor(0, -1) }
        addRepeatArrow(arrows, "→") { moveCursor(0, 1) }
        editor = EditText(this).apply {
            setTextColor(Color.BLACK); setHintTextColor(Color.GRAY); setHint("Open a text file to view or edit")
            setBackgroundColor(Color.WHITE); gravity = Gravity.TOP or Gravity.START
            typeface = Typeface.MONOSPACE; textSize = 14f; minLines = 12
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setTextIsSelectable(true)
        }
        content.addView(editor, LinearLayout.LayoutParams(-1, dp(340)))
        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { colorize() }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun TextView.textStyleBold() { setTypeface(typeface, Typeface.BOLD) }
    private fun status(s: String) { runOnUiThread { status.text = s } }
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
                throw Exception("GitHub HTTP $code: ${detail.ifBlank { "No error details returned" }}$permissionHint")
            }
            return if (response.isBlank()) JSONObject() else JSONObject(response)
        } finally {
            conn.disconnect()
        }
    }
    private fun requireRepositoryFields() {
        if (owner.text.toString().trim().isBlank()) throw Exception("Enter the GitHub owner (account or organization)")
        if (repo.text.toString().trim().isBlank()) throw Exception("Enter the repository name")
        if (branch.text.toString().trim().isBlank()) throw Exception("Enter the branch name (usually main)")
    }
    private fun baseRepo(): String {
        requireRepositoryFields()
        return "/repos/${enc(owner.text.toString().trim())}/${enc(repo.text.toString().trim())}"
    }
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun verifyToken() {
        activeToken = token.text.toString().trim()
        if (activeToken.isBlank()) { status("Enter a GitHub token first"); return }
        runTask("Verifying token and real GitHub repository access…") {
            requireRepositoryFields()
            // GitHub's current REST API supports GET /user for both classic and
            // fine-grained personal access tokens. Then verify the selected repo.
            val user = request("GET", "/user")
            val repository = request("GET", baseRepo())
            val login = user.optString("login", "authenticated account")
            val fullName = repository.optString("full_name", "${owner.text}/${repo.text}")
            status("GitHub authenticated: $login • Repository access confirmed: $fullName")
            currentPath = ""
            loadTree()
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

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == CREATE_REPOSITORY_LIST_TXT && resultCode == RESULT_OK) {
            val uri = data?.data
            if (uri == null) {
                status("No save location selected")
                return
            }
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
                    appendLine("TYPE\tPATH")
                    for (i in 0 until treeData.length()) {
                        val item = treeData.getJSONObject(i)
                        val type = if (item.optString("type") == "tree") "FOLDER" else "FILE"
                        appendLine("$type\t${item.optString("path")}")
                    }
                }
                contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use {
                    it.write(textContent)
                } ?: throw Exception("Could not open the selected text file")
                status("Repository list saved as TXT (${treeData.length()} entries)")
            }
        }
    }

    private fun drawTree(): Unit {
        runOnUiThread {
        tree.removeAllViews()
        val prefix = if (currentPath.isBlank()) "" else "$currentPath/"
        val dirs = linkedSetOf<String>()
        val files = mutableListOf<Pair<String,String>>()
        for (i in 0 until treeData.length()) {
            val item = treeData.getJSONObject(i); val path = item.getString("path")
            if (!path.startsWith(prefix) || path == currentPath) continue
            val rest = path.removePrefix(prefix)
            if (rest.contains("/")) dirs.add(rest.substringBefore("/"))
            else if (item.optString("type") == "blob") files.add(path to item.optString("sha"))
            else dirs.add(rest)
        }
        dirs.sorted().forEach { dir ->
            tree.addView(TextView(this).apply {
                text = "📁  $dir"; textSize = 15f; setPadding(dp(8), dp(8), dp(8), dp(8))
                setOnClickListener { currentPath = if (currentPath.isBlank()) dir else "$currentPath/$dir"; drawTree() }
                setOnLongClickListener { selectedPath = if (currentPath.isBlank()) dir else "$currentPath/$dir"; status("Selected folder: $selectedPath"); true }
            })
        }
        files.sortedBy { it.first }.forEach { (path, _) ->
            tree.addView(TextView(this).apply {
                text = "📄  ${path.substringAfterLast('/')}"; textSize = 14f
                setPadding(dp(20), dp(7), dp(8), dp(7))
                setOnClickListener { openFile(path) }
                setOnLongClickListener { selectedPath = path; status("Selected: $path"); true }
            })
        }
        if (dirs.isEmpty() && files.isEmpty()) tree.addView(TextView(this).apply { text = "Empty folder"; setPadding(8,8,8,8) })
        }
    }
    private var selectedPath = ""
    private fun openFile(path: String) = runTask("Opening $path…") {
        val obj = request("GET", "${baseRepo()}/contents/${path.split("/").joinToString("/") { enc(it) }}?ref=${enc(branch.text.toString())}")
        val content = android.util.Base64.decode(obj.getString("content").replace("\n",""), android.util.Base64.DEFAULT)
        currentFile = path; currentSha = obj.optString("sha")
        runOnUiThread { pathLabel.text = path; editor.setText(String(content, Charsets.UTF_8)); status("Opened $path") }
    }
    private fun saveFile(path: String, message: String, delete: Boolean = false, newPath: String? = null) {
        val body = JSONObject().put("message", message).put("branch", branch.text.toString())
        if (delete) body.put("sha", currentSha ?: throw Exception("Select a file first"))
        else {
            body.put("content", android.util.Base64.encodeToString(editor.text.toString().toByteArray(), android.util.Base64.NO_WRAP))
            if (currentSha != null && path == currentFile) body.put("sha", currentSha)
        }
        request(if (delete) "DELETE" else "PUT",
            "${baseRepo()}/contents/${path.split("/").joinToString("/") { enc(it) }}", body)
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
    private fun prompt(title: String, hint: String, callback: (String) -> Unit) {
        val input = EditText(this).apply { this.hint = hint }
        android.app.AlertDialog.Builder(this).setTitle(title).setView(input)
            .setNegativeButton("Cancel", null).setPositiveButton("OK") { _, _ -> callback(input.text.toString()) }.show()
    }
    private fun addFile() = prompt("Add file", "file name (relative path)") { name ->
        val path = joinPath(name)
        runTask("Creating file…") { request("PUT","${baseRepo()}/contents/${path.split("/").joinToString("/") { enc(it) }}",
            JSONObject().put("message","Add $path").put("branch",branch.text.toString())
                .put("content",android.util.Base64.encodeToString(byteArrayOf(),android.util.Base64.NO_WRAP))); loadTree() }
    }
    private fun addFolder() = prompt("Add folder", "folder name") { name ->
        val path = joinPath("$name/.gitkeep")
        runTask("Creating folder…") { request("PUT","${baseRepo()}/contents/${path.split("/").joinToString("/") { enc(it) }}",
            JSONObject().put("message","Add folder $name").put("branch",branch.text.toString())
                .put("content",android.util.Base64.encodeToString(byteArrayOf(),android.util.Base64.NO_WRAP))); loadTree() }
    }
    private fun joinPath(name: String) = if (currentPath.isBlank()) name.trim('/') else "$currentPath/${name.trim('/')}"
    private fun commitChanges() {
        val path = currentFile ?: run { status("Open a file before committing"); return }
        runTask("Committing…") { saveFile(path,"Update $path"); currentSha = null; loadTree(); status("Committed $path") }
    }
    private fun deleteProject() = confirm("Delete this project? This removes the repository.") {
        runTask("Deleting repository…") { request("DELETE",baseRepo()); status("Repository deletion requested") }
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
                request("PUT","${baseRepo()}/contents/${dest.split("/").joinToString("/") { enc(it) }}",
                    JSONObject().put("message","Move $selectedPath to $dest").put("branch",branch.text.toString()).put("content",android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP)))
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
            entries.forEach { (path, bytes) ->
                val encodedPath = path.split("/").joinToString("/") { enc(it) }
                val existing = request("GET","${baseRepo()}/contents/$encodedPath?ref=${enc(branch.text.toString())}", allowNotFound = true)
                val body = JSONObject().put("message","Import $path").put("branch",branch.text.toString())
                    .put("content",android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP))
                if (existing.has("sha")) body.put("sha",existing.getString("sha"))
                request("PUT","${baseRepo()}/contents/$encodedPath",body)
            }
            replaceOnImport = false
            status("Imported ${entries.size} files")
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
        val b=button(label,action)
        b.setOnLongClickListener { val h=android.os.Handler(mainLooper); val runnable=object:Runnable{
            override fun run(){ action(); h.postDelayed(this,90) }
        }; h.post(runnable); b.setOnTouchListener { _, e ->
            if(e.action==android.view.MotionEvent.ACTION_UP || e.action==android.view.MotionEvent.ACTION_CANCEL) h.removeCallbacks(runnable)
            false
        }; true }
        parent.addView(b)
    }
    private fun moveCursor(lines: Int, cols: Int) {
        val text=editor.text; var p=editor.selectionStart.coerceAtLeast(0)
        if(cols!=0) p=(p+cols).coerceIn(0,text.length) else {
            val start=text.toString().substring(0,p).count { it=='\n' }
            val target=(start+lines).coerceAtLeast(0)
            val linesArr=text.toString().split("\n")
            if(target<linesArr.size) p=linesArr.take(target).sumOf { it.length+1 } + (p - (0..start).sumOf { linesArr[it].length+1 }).coerceAtLeast(0).coerceAtMost(linesArr[target].length)
        }
        editor.setSelection(p.coerceIn(0,text.length))
    }
    private fun toggleFullscreen(content: LinearLayout) {
        fullscreen=!fullscreen
        for(i in 0 until content.childCount) {
            val v=content.getChildAt(i)
            if(v===editor || v===pathLabel) v.visibility=View.VISIBLE
            else v.visibility=if(fullscreen) View.GONE else View.VISIBLE
        }
        status(if(fullscreen) "Editor full screen • tap system Back to return" else "Full screen closed")
    }
    private fun colorize() {
        // Lightweight syntax coloring: applied to visible editor text without changing the stored content.
        val s=editor.text ?: return
        val value=s.toString()
        val colors=listOf("fun " to Color.rgb(130,60,180), "class " to Color.rgb(30,90,180),
            "import " to Color.rgb(20,130,100), "val " to Color.rgb(180,80,30), "var " to Color.rgb(180,80,30))
        val selectionStart=editor.selectionStart; val selectionEnd=editor.selectionEnd
        s.clearSpans()
        colors.forEach { (word,c) ->
            var i=value.indexOf(word)
            while(i>=0){ s.setSpan(android.text.style.ForegroundColorSpan(c),i,i+word.length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); i=value.indexOf(word,i+word.length) }
        }
        var i=value.indexOf("//")
        while(i>=0){ val end=value.indexOf('\n',i).let{if(it<0)value.length else it}; s.setSpan(android.text.style.ForegroundColorSpan(Color.GRAY),i,end,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); i=value.indexOf("//",end) }
        if(selectionStart>=0 && selectionEnd>=0 && selectionEnd<=s.length) editor.setSelection(selectionStart,selectionEnd)
    }
    private fun runTask(label: String, task: () -> Unit) {
        status(label)
        worker.execute { try { task() } catch(e:Exception) { status("Error: ${e.message ?: "unknown error"}") } }
    }
    override fun onDestroy() { worker.shutdown(); super.onDestroy() }
}
