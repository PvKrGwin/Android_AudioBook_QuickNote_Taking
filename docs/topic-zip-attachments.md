# ZIP attachments in Topics

Android and Windows can add a ZIP archive as a Topic file point. Open the desired
folder or subfolder, choose **Add point → ZIP archive** on Android or **+ ZIP** on
Windows, and select the `.zip` file. Uppercase `.ZIP` filenames are accepted too.
The general file attachment option continues to accept ZIP files and other files.

Enter a heading for each new picture, file or ZIP point. Android asks before
file selection and Windows asks after selection. The collapsed point shows the
heading. Expand it to see the original filename separately. Changing the heading
keeps that name, and replacing the file updates the name without changing the
heading. Older points retain their existing headings. Use **Open ZIP** in the
expanded details to hand the file to an installed archive app.
If the device has no suitable app, Rider Notes reports that it could not open the
file.

Rider Notes stores the ZIP intact. Its contents are not extracted into the Topic
folder. Rename, additional notes, linking a point into another folder, replacing
the attachment and deletion follow the existing file-point behavior.

The ZIP is included in normal backup and cloud sync as an attachment, with the
existing size, integrity, storage and cloud-conflict checks. Cloud-only ZIP files
are restored through the existing download path when opened. Their stored bytes
are included in the device storage count.

The existing attachment data format is retained so ZIP points can travel between
Android and Windows without a new library schema. Older builds can still treat
them as generic file attachments, without the ZIP-specific controls and labels.
