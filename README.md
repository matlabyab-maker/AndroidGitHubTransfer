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

## Repository creation and bookmarks
- **New Repository** creates a GitHub repository with a README and can request an initial branch name. If that differs from the GitHub account's default branch, the app asks GitHub to rename the initialized branch.
- In **ALL REPOSITORIES**, tap the star beside a repository to bookmark or unbookmark it. Bookmarks are stored separately from the active repository and bookmarked repositories sort to the top.
- The current revision's New Repository and bookmark code still requires GitHub Actions build and Android device testing.

## Important implementation limits in this starter
- The GitHub token is encrypted with AES-GCM using an Android Keystore-managed key before it is saved in app-private preferences. The token remains visible in the input field and process memory while the app is in use; clearing app data or losing the Keystore key may require entering it again.
- Clipboard Copy/Move/Paste is implemented for selected files and folders within the same repository and branch; see Phase 3 for limitations. ZIP import/export use Android document pickers. ZIP import uses Git Blobs + Trees + Commit + Ref APIs to publish all imported files in one commit; ZIP export still fetches repository files through the Contents API.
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


## Sending this project to GitHub through AndroidGitHubTransfer
1. Open AndroidGitHubTransfer on the Android device and connect a GitHub token.
2. Open the destination repository and select the intended branch.
3. Choose **Import Project** and select `AndroidGitHubTransfer.zip`.
4. Review the destination carefully. The ZIP importer publishes the imported project as one Git commit; use a test repository first.
5. Wait for the import result, then refresh the repository and confirm the root contains `settings.gradle`, `build.gradle`, `app/`, `.github/`, `README.md`, and `REQUIREMENTS.txt`.
6. GitHub Actions should start after the commit because the workflow listens to pushes on all branches. Check the Actions result and download the debug APK artifact only after a successful build.

The ZIP is a transfer package for the app's existing Import Project workflow. It does not directly connect this ChatGPT session to the user's GitHub account and does not bypass GitHub token permissions.


## Phase 2 — Repository sorting and management (2026-12-16)
- The All Repositories panel now supports local sorting by last push date (`pushed_at`), GitHub topics (work type), primary language (output category), repository name, and GitHub-reported size (KB). A direction button switches ascending/descending order. Bookmarked repositories remain grouped before other repositories, and bookmark-only filtering remains available.
- Each repository card now has **RENAME** and **BRANCHES** actions. Repository rename uses GitHub's repository update endpoint. Branch management lists branches and supports creating a branch from the current default branch, renaming a non-default branch, and deleting a non-default branch after confirmation.
- The current metadata mapping is explicit: Work type = GitHub repository topics; Output type = GitHub's detected primary programming language. This is not yet a classifier for APK/ZIP/PDF or other build artifacts. Repositories without topics or a detected language are shown as Unspecified.
- Branch listing currently requests up to 100 branches. The app does not offer default-branch deletion or renaming through this panel. GitHub permissions, branch protection, and repository policy may reject management operations.
- Build and real GitHub/device verification are still required.

## Phase 3 — Copy / Move / Paste
- Select one or more files and/or folders using the repository list checkboxes (or long-press a single item).
- Tap **Copy** or **Move** to stage the selection in the in-app clipboard.
- Navigate to the destination folder, then tap **Paste**. Original filenames and nested folder paths are preserved.
- The clipboard is limited to the same repository and branch. Existing destination files are rejected rather than silently overwritten.
- Move copies all destination files first and only then starts deleting source files. GitHub API operations are not atomic; partial destination files can remain if an operation fails. Each file is committed separately, so large transfers can be slow.
- Empty folders are not transferred. Test on a disposable repository before using Move on important content.


## Phase 4 — Secure token storage
GitHub Personal Access Tokens are now encrypted with AES-GCM before being saved in app-private preferences. The AES key is generated and managed by Android Keystore. Existing plaintext token preferences are migrated when possible and then removed. If the Keystore key is unavailable or encryption fails, the app does not save the token in plaintext and asks the user to enter it again. This source change still requires an Android build and device verification.

## Phase 5 — Share repository content
- Tap **Share** in the repository toolbar. If one or more files/folders are selected, only those tracked files (including descendants of selected folders) are packed; if nothing is selected, the complete loaded repository tree is packed.
- The app creates a temporary ZIP in its private cache and opens Android's Sharesheet. Choose a compatible messaging, cloud-storage, or browser app (including InWorking if it appears in the Android share targets).
- The ZIP is shared through AndroidX FileProvider using a temporary content URI and read permission; the app does not expose a raw filesystem path.
- The share operation downloads current file contents from the selected GitHub branch. It requires a valid token and a refreshed repository tree. Temporary ZIPs are stored in app cache and may be removed by Android when storage is needed.


## مرحله ششم — پشتیبانی از قالب‌های آرشیو

در این مرحله، انتخاب‌گر Import Project علاوه بر ZIP، قالب‌های TAR، TAR.GZ/TGZ، TAR.BZ2/TBZ2 و TAR.XZ/TXZ را نیز می‌پذیرد. فایل‌های فشرده تکی GZIP، BZIP2 و XZ نیز به‌عنوان یک فایل منفرد وارد مخزن می‌شوند. استخراج در پوشه موقت انجام می‌شود و مسیرهای مشکوک شامل `..` یا خروج از پوشه مقصد رد می‌شوند. پس از استخراج، فایل‌ها طبق روال قبلی در قالب یک Git commit ثبت می‌شوند.

قالب‌های RAR و 7Z در این نسخه پشتیبانی نمی‌شوند و برنامه آن‌ها را با پیام روشن رد می‌کند؛ بنابراین این فایل‌ها اشتباهاً به‌عنوان فایل عادی وارد مخزن نخواهند شد. خروجی پروژه همچنان ZIP است.


## Phase 7 — RAR and 7Z import
The Import Project picker also accepts `.rar` and `.7z` archives. 7Z files are read with Apache Commons Compress, while RAR files are extracted with Junrar 8.1.2. These formats are extraction-only; the app does not create RAR/7Z archives. Entry paths are checked to prevent absolute-path and `..` traversal before files are written into the temporary import folder. The archive itself is staged temporarily in app-private storage and removed after the extraction attempt.

Password-protected archives are not yet supported by an in-app password prompt, and multi-volume archive sets are not guaranteed. The expanded import support still requires a successful Android build and device tests. Junrar is used only for extraction, not for creating or modifying RAR archives.


## General file import and image preview

Use **Import Files** to select one or multiple files of any type from Android's document picker, or **Import Folder** to recursively import a selected folder tree while preserving relative paths. The importer does not restrict extensions or MIME types and uploads the original bytes to the currently open repository folder. Existing paths are not overwritten; a numbered filename is chosen instead. The selected batch is committed in one Git commit.

Common raster image formats are recognized for an in-app preview where the Android device has a compatible decoder. Files that cannot be previewed (including unsupported vector/icon formats) can still be imported as original binary files. Common binary types are detected by extension and content heuristics and are not sent to the text editor.

The current GitHub API upload path is protected by a 15 MB per-file limit to reduce memory use. Larger-file streaming and Git LFS support are not included in this stage.


## Report result indicator
- A circular indicator appears at the right side of the report bar.
- It blinks green after a recognized successful operation and red after an operation error.
- The last result remains displayed during intermediate progress updates until the next reported result.
- Device testing is still required to verify every operation's completion message.

## Project export actions (updated)
- The repository action strip begins with **Replace This Project**, followed by **EXPORT GREEN BUILDS**, then **DOWNLOAD THIS PROJECT**.
- **DOWNLOAD THIS PROJECT** saves the selected repository branch as a ZIP through Android's document picker.
- **EXPORT GREEN BUILDS** checks the authenticated account's repositories and looks at the latest GitHub Actions run on each repository's default branch. It exports source files for repositories whose latest run is completed with `success` into one ZIP, with a separate top-level folder for each repository.
- The green/red indicator reflects whether matching successful-build projects were exported or the export operation failed. No successful project found is shown as red.
- The token must have repository read access and Actions read access (for private repositories). The GitHub API and ZIP size/rate limits apply; this version checks up to the first 100 repositories returned by GitHub.

## UI correction — version 1.1
- The first three controls in the project-action strip are now created in their required order: **REPLACE THIS PROJECT**, **EXPORT GREEN BUILDS**, **DOWNLOAD THIS PROJECT**. They are inserted directly in order rather than repositioned after other controls.
- The repository control row now has three equal-width actions: **NEW REPOSITORY**, **ALL REPOSITORIES**, and **SEARCH REPOSITORIES**.
- Repository search filters the account's loaded repository list by repository full name/name, owner, description, language, and topics. Selecting a result loads its owner, repository, and default branch into the manager.
- Android versionCode/versionName advanced to 2 / 1.1.
- CI artifact name includes the GitHub Actions run number and contains build-info.txt with run number, commit SHA, and branch to help distinguish a fresh build from an older artifact.

## UI order update — version 1.2
- The **Commit** action is now the fourth button from the left in the project action strip, immediately after **REPLACE THIS PROJECT**, **EXPORT GREEN BUILDS**, and **DOWNLOAD THIS PROJECT**.
- Android versionCode/versionName advanced to 3 / 1.2.

## UI correction — version 1.3
- The green **COMMIT** button is explicitly placed as the fourth control in the project action strip, directly after Replace This Project, Export Green Builds, and Download This Project.
- Its green background and white text are retained.
- The label is uppercase **COMMIT** to make the action easy to identify.
- Android versionCode/versionName advanced to 4 / 1.3. CI build identity now records app_version=1.3.

## UI order update — version 1.4
- Moved **DELETE REPOSITORIES (BULK)** to the first/leftmost position in the repository action strip.
- Kept its red background and yellow text so the destructive action remains visually distinct.
- Android versionCode/versionName advanced to 5 / 1.4; CI build identity records app_version=1.4.


## UI update — version 1.5
- Removed the red **DELETE REPOSITORIES (BULK)** button from the main repository action strip, as requested.
- Kept the **ALL REPOSITORIES** panel and its **DELETE SELECTED** action unchanged.
- Kept the existing repository-deletion implementation in the source; no deletion behavior or other toolbar actions were changed.
- Android versionCode/versionName set to 6 / 1.5; CI build identity records app_version=1.5.


## UI update — version 1.6
- Moved the red **DELETE SELECTED** action out of the All Repositories panel action row.
- Placed **DELETE SELECTED** immediately after the green **COMMIT** button in the main horizontal project-action strip.
- The action still uses the existing selected-repository set and existing permanent-deletion confirmation flow; repository selection remains in the All Repositories list.
- No other action buttons or deletion logic were changed.
- Android versionCode/versionName advanced to 7 / 1.6; CI build identity records app_version=1.6.


## UI correction and build identity — version 1.7
- Re-confirmed the latest agreed toolbar: the red **DELETE SELECTED** button appears immediately after the green **COMMIT** button.
- The obsolete **DELETE REPOSITORIES (BULK)** button is absent from the main toolbar and must not be restored.
- **DELETE SELECTED** is not shown in the All Repositories panel action row; repository selection remains there.
- The separate **Delete Repository** single-repository action remains unchanged.
- Advanced Android versionCode/versionName to 8 / 1.7.
- GitHub Actions build identity and artifact name now explicitly include v1.7 and the workflow run number to distinguish a fresh build from an older cached/downloaded artifact.
- Source/ZIP checks passed; an actual GitHub Actions build and device installation still need to be run to verify the APK.


## Commit History and selective exports (2026-12-29)
- Added a **COMMIT HISTORY** action for the currently selected owner/repository and branch.
- Loads up to the latest 100 commits from GitHub and displays each commit's short SHA, author, date, and first-line message.
- Supports multi-selection, Select All, and Clear.
- **SAVE HISTORY** stores the fetched commit list locally in app-private preferences for offline viewing; **LOAD SAVED** displays that saved copy without a network request. Use Refresh to retrieve current GitHub history.
- **Download ZIP** exports a complete repository snapshot for each selected commit. Each snapshot is placed under a folder named with that commit's short SHA in one ZIP.
- **Changed Files** exports the changed file contents for each selected commit, preserving repository paths under the short-SHA folder. Deleted files are omitted.
- **PATCH / DIFF** saves the patch text returned by GitHub for the selected commits. GitHub may omit patch text for binary files or very large changes; those files are clearly noted.
- Each export uses Android's system Create Document picker so the user chooses the destination.
- Requires GitHub read access to repository contents and commit history. Large repositories/large selections can take time and are subject to GitHub API limits. Full snapshot export stops with a clear message if GitHub marks the recursive tree as truncated.
- Source changes require GitHub Actions / Android build and device verification; this package does not claim a successful build for version 1.8.
