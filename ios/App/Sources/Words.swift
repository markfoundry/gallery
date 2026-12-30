import Foundation
import GalleryCore

/**
 * Every word the app shows, in one place so the wording is tested (it makes promises about what is sent). The sentences are the Android app's
 * (`CloudText.kt`, `BackupMessages`, `CloudSetupFlow.kt`, `PRIVACY.md`) with "iPhone" for "phone", and only where they are true here. UK spelling, no em dashes,
 * the app's name only from `AppInfo.name`.
 */
enum Words {
    static let name = AppInfo.name

    // MARK: numbers

    static func count(_ n: Int, _ one: String, _ many: String, locale: Locale = .current) -> String {
        "\(n.formatted(.number.locale(locale))) \(n == 1 ? one : many)"
    }

    /// Decimal units, one decimal place: "1.2 GB".
    static func size(_ bytes: Int64, locale: Locale = .current) -> String {
        let (value, unit): (Double, String) = bytes >= 1_000_000_000 ? (Double(bytes) / 1e9, "GB") : bytes >= 1_000_000 ? (Double(bytes) / 1e6, "MB") : (Double(bytes) / 1e3, "KB")
        return "\(value.formatted(.number.precision(.fractionLength(1)).locale(locale))) \(unit)"
    }

    /// "5 Jan 2027", the month in English with no locale's own abbreviation.
    static func day(_ date: Date, calendar: Calendar = .current) -> String {
        String(SigningProfile.endsOn(date, calendar: calendar).dropFirst("Signing ends on ".count))
    }

    static let filesFailed = "\(name) could not open its own files on this iPhone. Free up some space, then open it again."

    // MARK: photo access

    enum Access {
        static let askTitle = "Allow access to your photos"
        static let askBody = "\(name) reads your photos and videos to back them up. It never changes or deletes them."
        static let askButton = "Allow access"
        static let limited = "Allow access to all photos to back them up"
        static let limitedBody = "With only some photos allowed, new photos would be left out without a word. In Settings, choose Photos, then Full Access."
        static let denied = "Photo access is off"
        static let deniedBody = "Turn it on in Settings to back up: choose Photos, then Full Access."
        static let openSettings = "Open Settings"
    }

    // MARK: setup

    enum Setup {
        static let title = "Back up to the cloud"
        static let intro = "Photos and videos are encrypted on this iPhone, then sent to a bucket of your own at a service that speaks the S3 standard."
        static let joins = "To add this iPhone to the backup your other phone makes, type the same bucket and folder, then its recovery code."
        static let endpoint = "Endpoint"
        static let region = "Region"
        static let bucket = "Bucket"
        static let folder = "Folder"
        static let keyId = "Key ID"
        static let appKey = "Application key"
        static let show = "Show"
        static let hide = "Hide"
        static let test = "Test connection"
        static let testing = "Looking at the bucket"
        static let endpointHint = "s3.us-west-004.backblazeb2.com"
        static let folderHint = "Optional, for example phone"

        static func regionHint(_ fromHost: String?) -> String {
            fromHost.map { "Leave empty to take it from the endpoint (\($0))" } ?? "Leave empty for \(CloudForm.defaultRegion)"
        }

        static let existingTitle = "This folder holds a backup"
        static let existingIntro = "Type its recovery code to use it from this iPhone. Nothing in the bucket is changed."
        static let codeField = "Recovery code"
        static let continueButton = "Continue"
        static let emptyTitle = "This folder is empty"
        static let emptyBody = "This iPhone adds to the backup your other phone makes. Set that one up first, then type the same bucket and folder here."
        static let notEmptyTitle = "This folder already holds files"
        static let notEmptyBody = "\(name) uses only a folder that holds its own backup, so it never mixes with files that are not its own. Type the folder name your other phone uses."
        static let doneTitle = "This iPhone now backs up to the bucket"
        static let anotherBucketTitle = "Another bucket is in use"
        static let anotherBucketBody = "This iPhone already keeps the key and recovery code of another bucket or folder. Setting up this one would remove them from this iPhone, and only the recovery code you wrote down can open the old backup. Forget them first if you mean to."
        static let forgetSaved = "Forget the saved key"
        static let forgetSavedConfirm = "Forget the key and recovery code of the other bucket?"
        static let forgetSavedBody = "\(name) removes them from this iPhone, with its notes of what was copied there. Nothing in that bucket is deleted. Without your written copy of the code that backup cannot be opened again."
        static let back = "Back"
        static let couldNotKeep = "Could not keep the key on this iPhone"
        static let couldNotKeepBody = "Nothing was set up. Try again."
    }

    enum Code {
        static let vault = "That is your Vault's code. This backup has a recovery code of its own."
        static let checksum = "A character is wrong. Check the code and type it again."
        static func length(_ n: Int) -> String { "The code has 32 characters (8 groups of 4). You typed \(n)." }
        static func character(_ c: Unicode.Scalar) -> String { "\"\(Character(c))\" is not used in a code." }
        static let notThisBackup = "That is not the recovery code of this backup."
        static let keyMissingTitle = "The key file of this backup is missing"
        static let keyMissingBody = "The folder holds the backup's marker but not its key file, so no recovery code can be checked against it. Your other phone writes the key file again at its next backup. Then try again here."
        static let emptyKeyTitle = "This backup cannot be used"
        static let emptyKeyBody = "Its key is empty (an earlier setup was cut short), so nothing in it can be used, and any file that was already uploaded to it is readable by anyone who can read the bucket. Delete those objects in the bucket (with your provider's own tools), or choose another, empty folder, and set up a new backup."

        /// What is wrong with what was typed, nil when it is a code.
        static func problem(_ parsed: CloudCode.Parsed) -> String? {
            switch parsed {
            case .ok: return nil
            case .vaultCode: return vault
            case .badChecksum: return checksum
            case let .wrongLength(n): return length(n)
            case let .badCharacter(c): return character(c)
            }
        }
    }

    // MARK: consent

    enum Consent {
        static let title = "Send encrypted copies to this bucket?"
        static let whatGoesWithThem = "With the copies go three things your provider sees: your key ID in each request's signature, how big each copy is and when it arrives, and the folder name you type, which is part of the address of every request. The network on the way does not see the folder name (the connection is encrypted), but \(name) does not encrypt it, so keep anything private out of it."

        static func body(host: String, bucket: String) -> String {
            "\(name) will connect to \(host) and use the bucket \(bucket). Every photo and video is encrypted on this iPhone before it leaves it. \(whatGoesWithThem) Nothing is sent or read until you allow this."
        }

        static let allow = "Allow and test"
        static let cancel = "Cancel"
    }

    // MARK: the Back up page

    enum Backup {
        static let title = "Back up"
        static let now = "Back up now"
        static let stop = "Stop"
        static let running = "Backing up"
        static let stopping = "Stopping"
        static let whileOpen = "A backup runs while this app is open. Keep it open until it ends."
        static let never = "Not backed up yet"
        static let libraryChanged = "Your library changed since the last backup."
        static let rules = "When to back up"
        static let wifiOnly = "Only on Wi-Fi"
        static let wifiOnlySummary = "Backups use Wi-Fi only. Turn this off to use mobile data as well."
        static let charging = "Only while charging"
        static let chargingSummary = "For backups iOS starts by itself in the background, when it chooses. This version does not start those yet."
        static let duplicates = "Skip files already backed up"
        static let duplicatesSummary = "Only files that are exactly the same are skipped."
        static func destination(bucket: String, folder: String, host: String) -> String { folder.isEmpty ? "\(bucket) on \(host)" : "\(bucket)/\(folder) on \(host)" }

        static func lastRun(_ atMs: Int64, now: Date = Date(), calendar: Calendar = .current, locale: Locale = .current) -> String {
            let at = Date(timeIntervalSince1970: Double(atMs) / 1000)
            let time = at.formatted(Date.FormatStyle(date: .omitted, time: .shortened).locale(locale))
            if calendar.isDate(at, inSameDayAs: now) { return "Last backup today at \(time)" }
            return "Last backup on \(day(at, calendar: calendar)) at \(time)"
        }
    }

    /// What to back up (O9): asked in setup, with no date chosen for the user.
    enum DateRule {
        static let title = "What to back up"
        static let everything = "Back up everything"
        static let everythingSummary = "Every photo and video on this iPhone."
        static let from = "Only items added from a day on"
        static let fromSummary = "For when your other phone already holds the older ones. Items added before that day are left out."
        static let day = "Added from"
        static let choose = "Choose what to back up."
        static let notChosen = (title: "Choose what to back up", body: "Choose between everything and items added from a day on, under What to back up. Nothing was sent.")
    }

    /// How a run's end reads: a title, and a line for each count that is not zero.
    struct RunWords: Equatable {
        let title: String
        let lines: [String]
        let isProblem: Bool
    }

    static func run(_ r: RunResult, hiddenLeftOut: Int, burstLeftOut: Int = 0, dateRuleMs: Int64?, locale: Locale = .current, calendar: Calendar = .current) -> RunWords {
        var lines: [String] = []
        if r.uploaded > 0 { lines.append(count(r.uploaded, "file copied", "files copied", locale: locale)) }
        if r.alreadyThere > 0 { lines.append(count(r.alreadyThere, "file was in the bucket already", "files were in the bucket already", locale: locale)) }
        if r.unchanged > 0 { lines.append(count(r.unchanged, "file backed up before", "files backed up before", locale: locale)) }
        if r.skippedByDate > 0, let rule = dateRuleMs {
            lines.append(count(r.skippedByDate, "item", "items", locale: locale) + " added before \(day(Date(timeIntervalSince1970: Double(rule) / 1000), calendar: calendar)) left out")
        }
        if r.notOnThisPhone > 0 { lines.append(r.notOnThisPhone == 1 ? "1 item is in iCloud, not on this iPhone" : "\(count(r.notOnThisPhone, "", "items", locale: locale)) are in iCloud, not on this iPhone") }
        if r.needsRoom > 0 {
            // The size is known only once a file was exported whole: a disk that filled during the export says nothing of it.
            let largest = r.needsRoomLargest > 0 ? " (the largest needs \(size(r.needsRoomLargest, locale: locale)))" : ""
            lines.append((r.needsRoom == 1 ? "1 item needs" : "\(count(r.needsRoom, "", "items", locale: locale)) need") + " more free space on this iPhone" + largest)
        }
        if hiddenLeftOut > 0 { lines.append(hiddenLeftOut == 1 ? "1 hidden item is not backed up" : "\(count(hiddenLeftOut, "", "hidden items", locale: locale)) are not backed up") }
        if burstLeftOut > 0 {
            lines.append((burstLeftOut == 1 ? "1 photo of a burst is" : "\(count(burstLeftOut, "", "photos of bursts", locale: locale)) are") + " not backed up: only the photo each burst shows is")
        }
        if r.tooBig > 0 { lines.append(r.tooBig == 1 ? "1 file is too big for a bucket" : "\(count(r.tooBig, "", "files", locale: locale)) are too big for a bucket") }
        if r.failed > 0 { lines.append((r.failed == 1 ? "1 file" : count(r.failed, "", "files", locale: locale)) + " could not be copied. Back up now tries again.") }
        if let loss = LossWords.of(lost: r.lost, damaged: r.damaged, appName: AppInfo.name) { lines.append(loss.title) }
        if let why = r.ended {
            let w = ended(why)
            let before = r.uploaded > 0 ? "\(count(r.uploaded, "file", "files", locale: locale)) \(r.uploaded == 1 ? "was" : "were") copied before it stopped. " : ""
            return RunWords(title: w.title, lines: [before + w.body] + lines.dropFirst(r.uploaded > 0 ? 1 : 0), isProblem: true)
        }
        if r.stopped { return RunWords(title: "Stopped", lines: lines.isEmpty ? ["Back up now goes on from where it stopped."] : lines, isProblem: false) }
        return RunWords(title: lines.isEmpty ? "Nothing new to back up" : "Backed up", lines: lines, isProblem: false)
    }

    /// Why the destination ended a run (`BackupMessages.cloud`), with "iPhone" for "phone".
    static func ended(_ why: CloudWhy) -> (title: String, body: String) {
        switch why {
        case .wrongKey:
            return ("The bucket refused the key", "Check the key ID and the application key, that the key may use this bucket, and that the endpoint and the iPhone's date and time are right. Then back up again.")
        case .noBucket: return ("There is no bucket with that name", "Check the bucket name and the endpoint, and that the key is for this bucket. Then back up again.")
        case .noConnection: return ("Could not reach the bucket", "Check the connection, then try again. A backup goes on from where it stopped.")
        case .notAllowed: return ("Cloud backup is not allowed", "\(name) sends nothing to a bucket until you allow it. Set up the bucket again and allow it, then back up again.")
        case .full: return ("The bucket is full or over its limit", "Free up space, or raise the limit in your account with the provider. Then back up again to go on.")
        case .wrongEndpoint: return ("The endpoint or the region looks wrong", "The address sent the request somewhere else, or did not accept it. Check the endpoint and the region.")
        case .clock:
            return ("The date and time do not fit: the iPhone's, or the server's certificate",
                    "The bucket refuses requests from a clock that is minutes out, and a secure connection fails when the dates of the server's certificate do not fit the iPhone's date and time. It is the iPhone's date and time or the server's certificate (out of date, or not valid yet). To tell which: the iPhone's is wrong if its clock shows the wrong time or date, so set the date and time to automatic and back up again. If the clock is right, open the bucket's address in Safari: a warning there about the certificate is the server's, and only its owner can renew it.")
        case .badRepository: return ("This folder holds something else", "The key file in this folder is not one \(name) wrote (it is far too big), so nothing was read or changed. Use another folder in the bucket.")
        case .unverifiableEtag:
            return ("This bucket's answers cannot be checked",
                    "\(name) compares the fingerprint (the ETag) a bucket answers with what it sent. This bucket answered a different one every time for the same bytes, though the copy it holds is the right size, so a damaged copy could not be told from a good one and the backup stopped. The cause is this provider's fingerprint or something on the way that changes the data. Try another endpoint or another provider. The tries may have left copies of the file in the bucket, which your provider bills for: delete them with its own tools.")
        }
    }

    static let newerFormat = (title: "This backup was made by a newer \(name)", body: "Update \(name) to read or add to it. Nothing was changed in the bucket.")
    static let differentBackup = (title: "This bucket holds a different backup", body: "It does not open with this iPhone's recovery code, or its marker is gone. Use another folder in the bucket, or set up again with the recovery code of the backup that is there.")
    static let savedKeyUnusable = (title: "The saved key cannot be used", body: "\(name) cannot use the key and the recovery code it saved on this iPhone for this bucket, so nothing was sent. Set up this bucket again, with your key and the recovery code.")

    // MARK: Settings

    enum Settings {
        static let title = "Settings"
        static let destination = "Destination"
        static let change = "Change"
        static let keepScreenOn = "Keep the screen on while backing up"
        static let keepScreenOnSummary = "Only while this app is open."
        static let iCloud = "Download originals from iCloud over Wi-Fi"
        static func iCloudSummary(_ n: Int) -> String { n == 0 ? "Originals that are only in iCloud are skipped." : n == 1 ? "1 item is in iCloud, not on this iPhone." : "\(n.formatted()) items are in iCloud, not on this iPhone." }
        static let hidden = "Back up hidden photos"
        static func hiddenSummary(on: Bool, _ n: Int) -> String { on ? "Hidden photos are backed up too." : n == 1 ? "1 hidden item is not backed up." : "\(n.formatted()) hidden items are not backed up." }
        static let showCode = "Show the recovery code"
        static let showCodeSummary = "Asks for Face ID or your passcode first"
        static let privacy = "Privacy"
        static let forget = "Stop using this bucket"
        static let forgetSummary = "\(name) forgets the bucket, its key, the code and its list of copies on this iPhone. What is in the bucket stays there."
    }

    // MARK: the recovery code

    enum RecoveryCode {
        static let title = "Recovery code"
        static let reason = "Confirm it is you to see the code."
        static let needsLock = "Set a passcode on this iPhone to see the recovery code again."
        static let failed = "The code stays hidden: it was not confirmed that it is you."
        static let note = "This code is the only way to open the backup on a new phone. \(name) cannot get it back for you, and no one else can open the backup without it. Keep it in a safe place, away from this iPhone."
        static let show = "Show the code"
    }

    // MARK: Stop using

    enum StopUsing {
        static let title = Settings.forget
        static let confirm = "Stop using"
        static let cancel = "Cancel"

        static func body(_ destination: String) -> String {
            "\(name) forgets \(destination) on this iPhone: its key, the recovery code and the master key, the notes of what was copied, what was waiting to be added to the bucket's index, and the record of uploads it had begun. First it asks the bucket to cancel the uploads it had begun and not finished. Nothing else is deleted on this iPhone, and nothing in the bucket. Without your written copy of the code the backup cannot be opened again."
        }

        static let couldNot = "Could not forget the bucket: the iPhone has no room. Free up some space and try again."
        static let doneTitle = "This iPhone no longer uses the bucket"
        static let done = "Done"

        /// What became of the uploads this iPhone had begun and not finished.
        static func outcome(_ f: Forgotten) -> String {
            switch f {
            case .noneOpen: return "This iPhone had no unfinished upload on record."
            case let .cancelled(n): return n == 1 ? "The 1 unfinished upload it had begun was cancelled in the bucket." : "The \(n) unfinished uploads it had begun were cancelled in the bucket."
            case let .remain(n):
                return (n == 1 ? "1 unfinished upload it had begun stays" : "\(n) unfinished uploads it had begun stay")
                    + " in the bucket: it could not be reached, or would not cancel them. Your provider bills them as storage until your other phone clears them, at its first backup to this folder a day or more later, or until you delete them with your provider's own tools."
            }
        }
    }

    // MARK: signing

    enum Signing {
        static let title = "Signing"
        static func endsOn(_ expiry: Date, calendar: Calendar = .current) -> String { SigningProfile.endsOn(expiry, calendar: calendar) }
        static let summary = "Install it again from the Mac before then."
        static let reminder = "Remind me two days before"
        static let reminderSummary = "A notification at 10:00 two days before, or at the next 10:00 when less time is left. \(name) asks to show notifications when you turn this on."
        static let reminderRefused = "Notifications are off for \(name). Turn them on in Settings to get the reminder."
        static let reminderTitle = "Signing ends soon"
        static func reminderBody(_ expiry: Date, calendar: Calendar = .current) -> String { "\(endsOn(expiry, calendar: calendar)). Install \(name) again from the Mac before then." }
        static let weekly = "What to do each week"
        static let steps = [
            "Connect this iPhone to the Mac with a cable, or on the same Wi-Fi once Connect via network is on in Xcode's Devices window.",
            "Open the project in Xcode, choose this iPhone and press Run.",
            "Install over the top. Never delete the app first: deleting it removes its notes of what was copied and may remove its key. The bucket is safe either way.",
        ]
    }

    // MARK: privacy

    enum Privacy {
        static let title = "Privacy"
        static let short = [
            "\(name) collects nothing. Only if you set it up and allow it, it backs up to a bucket of your own, encrypted on this iPhone first. It never sends an identifier, and nothing else leaves the iPhone. A backup request carries the key ID of your bucket's key, in its signature, because your provider needs it to check the request; the application key itself is never sent. The folder name you give the backup is part of the address of each request: your provider sees it and the network on the way does not (the connection is encrypted), but \(name) does not encrypt it, so keep anything private out of it. There is no server of ours to send anything to.",
            "No account, no ads, no analytics, no crash reports. The only outside party this iPhone talks to for \(name) is the storage provider you chose, which gets the backup you set up, encrypted.",
        ]
        static let sentTitle = "What goes to the bucket"
        static let sent = "Each photo and video, encrypted on this iPhone with the backup's own key, a thumbnail of each, and an index of them (names, folders, file types, sizes, dates, dimensions and a fingerprint of each file), encrypted too. Your provider can see the key ID and the folder name, how many files there are, the exact size of each and when each was written, and your IP address. The application key and the recovery code are never sent. \(name) never deletes a copy in the bucket: it only cancels uploads that were begun and never finished, which would otherwise be billed."
        static let connectsTitle = "Where it connects"
        static let connects = "Only to the address you allowed, over https on port 443, and only while this app is open. Any other address is refused before anything is sent, and a redirect is never followed. iCloud downloads are Apple's own and happen only with their switch on."
        static let keptTitle = "What stays on this iPhone"
        static let kept = "The bucket's key, the recovery code and the backup's key are in this iPhone's Keychain, readable after the first unlock, and never moved to another device or to iCloud Keychain. The notes of what was copied and what waits to be added to the bucket's index are files of the app's own, left out of the iPhone's own backups. Deleting the app removes them."
        static let photosTitle = "Your photo library"
        static let photos = "\(name) only reads your library: it never changes or deletes a photo. It asks for access to all photos, since a backup of a hand-picked few would leave new photos out without saying so."
    }
}
