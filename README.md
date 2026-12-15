# AndroidGitHubTransfer

Android application starter for two-way Android ↔ GitHub repository transfer and management.

## Included in this first implementation
- Token type selector for Fine-grained and Classic Personal Access Tokens, plus token verification through `GET /user`.
- Repository owner/name/branch fields.
- Recursive Git tree loading and nested-folder navigation.
- Open and edit text files, commit file updates, create files and folders (`.gitkeep`).
- Delete repository with confirmation; move individual files by create-then-delete.
- Import a ZIP project into the selected repository branch, export the repository tree as ZIP, and replace tracked files from an imported ZIP after confirmation.
- Text editor with find, replace-all, select-all, fullscreen toggle, syntax-color hints, and repeating cursor arrows.
- GitHub Actions workflow builds on pushes to **all branches** (`branches: ["**"]`) and manual dispatch.

## Token permissions
Use a token belonging to an account with access to the target repository. For repository content operations, a fine-grained token generally needs **Contents: Read and write**; classic tokens generally need `repo` for private repositories (public-only use can require less). Account/repository policy may impose additional restrictions. Never share your token in chat or commit it to source control.

## Important implementation limits in this starter
- Token is currently entered for the active session only; secure encrypted persistence is not yet implemented.
- Clipboard Paste is still a placeholder. ZIP import/export use Android document pickers. ZIP import uses Git Blobs + Trees + Commit + Ref APIs to publish all imported files in one commit; ZIP export still fetches repository files through the Contents API.
- Folder move/delete transactions are not implemented for folders; individual file move uses create-then-delete.
- The editor is a lightweight text editor, not a full language-aware IDE. Syntax colors are basic keyword/comment hints.
- GitHub API file-size, tree-size, and rate limits still apply. Large imports can still take time because each file needs a blob upload request.

## Build
Open in Android Studio and build `:app:assembleDebug`. CI uses JDK 17 and `gradle assembleDebug`.

## UI sizing and colors
- Standard action buttons use approximately 100 × 53 dp; editor arrow buttons are smaller by design.
- Repository action buttons share one horizontally scrollable row to reduce vertical rows.
- Delete actions use a red background with yellow text.
- All other buttons use navy text.


## All repositories and editor behavior
- Use **All Repos** to fetch and browse all repositories available to the authenticated account.
- Long-press a repository card to load its owner, name, default branch, and file tree into the repository manager.
- Expand **ALL REPOSITORIES** to browse every accessible repository. Use the large checkboxes, Select All/Clear, and Delete Selected for multi-select permanent deletion; GitHub token permissions and account policy apply.
- The editor panel is inside the main page ScrollView. The whole editor panel travels with the page; its code viewport also scrolls internally for long files.
- The four cursor arrows support press-and-hold repeat; **Select All** selects the editable text.


## Main-page scrolling and All Repositories panel (2026-12-16)
- The editor panel is now inside the main page ScrollView. Scroll the main page to move the title, editor toolbar, arrow controls, and editor viewport together. The code viewport also has its own vertical scroll for long files.
- The full-width **ALL REPOSITORIES** button expands/collapses the repository list inside the main page. The panel includes large selection checkboxes, Select All, Clear, Refresh List, Save List TXT, and Delete Selected.
- Long-press a repository name (not its checkbox) to load it into the repository manager.
- ZIP import extracts to temporary storage using a streaming buffer, then uploads Git blobs and publishes them through a single Git tree/commit/ref update rather than committing each file separately. This reduces per-file commit overhead but still uploads one blob per file.
- Folder navigation uses an index of immediate children from the loaded recursive tree to avoid rescanning the full repository tree for each folder tap.
- Build and device verification remain pending; test with a valid token and non-critical repository before using Replace or Delete operations.
