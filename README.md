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
- Clipboard Paste is still a placeholder. ZIP import/export and replace-from-ZIP are implemented using Android document pickers and GitHub Contents API.
- Folder move/delete and bulk repository replacement need a Git Trees/Git Data based transaction layer; not implemented here.
- The editor is a lightweight text editor, not a full language-aware IDE. Syntax colors are basic keyword/comment hints.
- GitHub Contents API imposes file-size and rate limits. Large project import/export should use Git Trees/Blobs API and ZIP streaming.

## Build
Open in Android Studio and build `:app:assembleDebug`. CI uses JDK 17 and `gradle assembleDebug`.

## UI sizing and colors
- All action buttons use approximately 100 × 45 dp.
- Repository action buttons share one horizontally scrollable row to reduce vertical rows.
- Delete actions use a red background with yellow text.
- All other buttons use navy text.


## All repositories and editor behavior
- Use **All Repos** to fetch and browse all repositories available to the authenticated account.
- Long-press a repository card to load its owner, name, default branch, and file tree into the repository manager.
- Use **Delete Repositories (Bulk)** for multi-select permanent deletion; GitHub token permissions and account policy apply.
- The editor toolbar remains outside the repository page scroll area so it stays visible when the keyboard opens. The editor content scrolls independently.
- The four cursor arrows support press-and-hold repeat; **Select All** selects the editable text.
