# Plan: automatic exchange between two phones (not built)

Ships as a **second app** with its own package name, so the offline app keeps having no internet permission.

1. Each family uses its own Google Drive; there is no project server.
2. Drive scope `drive.file` only: the app sees the files it created, not the whole Drive or mail.
3. Encrypt on the phone before upload (AES-256-GCM). The key is random, shown as a QR code on one phone and scanned by the other. Google sees an unreadable file.
4. Only what `Core.shareData()` returns leaves the phone: shopping list, limits, records marked shared. Never sources, message texts, documents.
5. Merge is the existing `Core.merge()`: newer record wins, deletions travel as empty tombstones.
6. The database stays encrypted, unlock by fingerprint.
7. List every network address the app contacts in the README.

Limits to state plainly: an infected phone, someone else's fingerprint on the phone, a lost key (no recovery). Google Tasks and Calendar cannot be end-to-end encrypted.

Open questions: each user needs an OAuth client (own keys, or a verified app of the project); what to do with calendar events when the other phone deletes a task.
