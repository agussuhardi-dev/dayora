import AppKit
import ApplicationServices
import ServiceManagement

final class PairingCodeView: NSView {
    private let input = NSSecureTextField(frame: NSRect(x: 0, y: 68, width: 376, height: 26))
    private let feedback = NSTextField(labelWithString: "Paste the complete code from Dayora.")

    var code: String {
        ((input.currentEditor() as? NSTextView)?.string ?? input.stringValue)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    var field: NSView { input }

    init() {
        super.init(frame: NSRect(x: 0, y: 0, width: 376, height: 98))
        input.placeholderString = "Connection code"
        input.setAccessibilityLabel("Connection code")
        input.usesSingleLineMode = true
        input.cell?.isScrollable = true
        addSubview(input)

        let paste = NSButton(title: "Paste code", target: self, action: #selector(pasteCode))
        paste.frame = NSRect(x: 0, y: 31, width: 112, height: 30)
        paste.keyEquivalent = "v"
        paste.keyEquivalentModifierMask = [.command]
        addSubview(paste)

        feedback.frame = NSRect(x: 0, y: 4, width: 376, height: 20)
        feedback.textColor = .secondaryLabelColor
        addSubview(feedback)
    }

    required init?(coder: NSCoder) { nil }

    private func isValid(_ code: String) -> Bool {
        let parts = code.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 2, UUID(uuidString: String(parts[0])) != nil else { return false }
        return parts[1].utf8.count == 43 && parts[1].utf8.allSatisfy {
            (65...90).contains($0) || (97...122).contains($0) || (48...57).contains($0) || $0 == 45 || $0 == 95
        }
    }

    func validatedCode() -> String? {
        let value = code
        guard isValid(value) else {
            feedback.stringValue = "Enter the complete connection code from Dayora."
            window?.makeFirstResponder(input)
            return nil
        }
        return value
    }

    @objc private func pasteCode() {
        guard let text = NSPasteboard.general.string(forType: .string) else {
            feedback.stringValue = "Clipboard is empty. Copy the connection code from Dayora."
            return
        }
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard isValid(value) else {
            feedback.stringValue = "Clipboard does not contain a complete connection code."
            return
        }
        // End the secure field editor before replacing the value it was editing.
        window?.makeFirstResponder(nil)
        input.stringValue = value
        feedback.stringValue = "Code pasted. Click Connect."
    }
}

final class AgentMenu: NSObject, NSApplicationDelegate {
    private var item: NSStatusItem!
    private var toggle: NSMenuItem!
    private var startup: NSMenuItem!
    private var connectionItem: NSMenuItem!
    private var recordingItem: NSMenuItem!
    private var titlePermissionItem: NSMenuItem!
    private var titlePermissionGranted = false
    private var titlePermissionTimer: Timer?
    private var connectItem: NSMenuItem!
    private var logoutItem: NSMenuItem!
    private var loggingOut = false
    private var connectionState = "Checking connection…"
    private var connectionCheck: Process?
    private var connectionTimer: Timer?
    private var agent: Process?
    private var pairing = false
    private var afterStop: (() -> Void)?
    private var recorder: URL { Bundle.main.url(forResource: "dayora-agent", withExtension: nil)! }
    private var home: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Dayora Agent", isDirectory: true)
    }

    func applicationDidFinishLaunching(_ notification: Notification) {
        item = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        item.button?.title = ""
        let menu = NSMenu()
        menu.autoenablesItems = false
        connectionItem = NSMenuItem(title: "Connection: Checking…", action: nil, keyEquivalent: "")
        recordingItem = NSMenuItem(title: "Recording: Paused", action: nil, keyEquivalent: "")
        connectionItem.isEnabled = false
        recordingItem.isEnabled = false
        menu.addItem(connectionItem)
        menu.addItem(recordingItem)
        menu.addItem(.separator())
        add("Open Activity in Dayora", icon: "arrow.up.right.square", #selector(openDayora), to: menu)
        connectItem = add("Connect to Account…", icon: "link", #selector(connectAccount), to: menu)
        add("Check Connection", icon: "arrow.clockwise", #selector(refreshConnection), to: menu)
        toggle = add("Start Recording", icon: "record.circle", #selector(toggleRecording), to: menu)
        titlePermissionItem = add("Window Titles", icon: "text.alignleft", #selector(windowTitlePermission), to: menu)
        refreshTitlePermission()
        titlePermissionTimer = Timer.scheduledTimer(withTimeInterval: 5, repeats: true) { [weak self] _ in
            self?.refreshTitlePermission()
        }
        startup = add("Open at Login", icon: "power", #selector(toggleLaunchAtLogin), to: menu)
        updateStartup()
        menu.addItem(.separator())
        logoutItem = add("Log Out", icon: "rectangle.portrait.and.arrow.right", #selector(logOut), to: menu)
        add("Quit Dayora Agent", icon: "xmark.circle", #selector(quit), to: menu)
        item.menu = menu
        setMenuImage("record.circle", for: recordingItem)
        setConnectionStatus(connectionState)
        updateRecordingMenu()
        refreshConnection()
        connectionTimer = Timer.scheduledTimer(timeInterval: 20, target: self, selector: #selector(refreshConnection), userInfo: nil, repeats: true)
        if FileManager.default.fileExists(atPath: home.appendingPathComponent("connection").path) {
            start()
        } else {
            DispatchQueue.main.async { self.connectAccount() }
        }
    }

    @objc private func windowTitlePermission() {
        let prompt = kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String
        if !AXIsProcessTrustedWithOptions([prompt: true] as CFDictionary),
           let settings = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility") {
            NSWorkspace.shared.open(settings)
        }
        refreshTitlePermission()
    }

    private func refreshTitlePermission() {
        let granted = AXIsProcessTrusted()
        let newlyGranted = granted && !titlePermissionGranted
        titlePermissionGranted = granted
        titlePermissionItem.title = granted ? "Window Titles: Accessibility Allowed" : "Window Titles: Allow Accessibility…"
        if newlyGranted, agent != nil, afterStop == nil, !loggingOut {
            stop { [weak self] in self?.start() }
        }
    }

    @discardableResult
    private func add(_ title: String, icon: String, _ action: Selector, to menu: NSMenu) -> NSMenuItem {
        let entry = NSMenuItem(title: title, action: action, keyEquivalent: "")
        entry.target = self
        setMenuImage(icon, for: entry)
        menu.addItem(entry)
        return entry
    }

    private func alert(_ message: String, _ detail: String) {
        NSApp.activate(ignoringOtherApps: true)
        let value = NSAlert()
        value.messageText = message
        value.informativeText = detail
        value.runModal()
    }

    @objc private func openDayora() {
        let origin = Bundle.main.object(forInfoDictionaryKey: "DayoraOrigin") as? String ?? "https://dayora.mocking.biz.id"
        if let url = URL(string: origin + "/activity") { NSWorkspace.shared.open(url) }
    }

    private func setMenuImage(_ symbol: String, for entry: NSMenuItem) {
        entry.image = NSImage(systemSymbolName: symbol, accessibilityDescription: nil)
        entry.image?.isTemplate = true
    }

    private func updateRecordingMenu() {
        let active = agent != nil
        recordingItem.title = active ? "Recording: Active" : "Recording: Paused"
        setMenuImage(active ? "record.circle.fill" : "pause.circle", for: recordingItem)
        toggle.title = active ? "Pause Recording" : "Start Recording"
        setMenuImage(active ? "pause" : "play", for: toggle)
        toggle.isEnabled = !loggingOut && afterStop == nil && (active || FileManager.default.fileExists(atPath: home.appendingPathComponent("connection").path))

    }

    private func setConnectionStatus(_ status: String) {
        connectionState = status
        connectionItem.title = "Connection: " + status
        // Network outages do not unlink an account. Re-enable pairing after the server rejects its code.
        connectItem.isEnabled = !loggingOut && status == "Not connected"
        logoutItem.isEnabled = !pairing && !loggingOut &&
            FileManager.default.fileExists(atPath: home.appendingPathComponent("connection").path)
        item.button?.toolTip = "Dayora: " + status
        let symbol = status == "Connected" ? "checkmark.circle.fill" : "xmark.circle"
        setMenuImage(symbol, for: connectionItem)
        item.button?.image = NSImage(systemSymbolName: symbol, accessibilityDescription: status)
        item.button?.imagePosition = .imageOnly
        item.button?.image?.isTemplate = true
        updateRecordingMenu()
    }

    @objc private func refreshConnection() {
        guard connectionCheck == nil, !pairing, !loggingOut else { return }
        guard FileManager.default.fileExists(atPath: home.appendingPathComponent("connection").path) else {
            setConnectionStatus("Not connected")
            return
        }
        let child = Process()
        child.executableURL = recorder
        child.arguments = ["status"]
        let output = Pipe()
        child.standardOutput = output
        child.terminationHandler = { [weak self] process in
            let value = String(decoding: output.fileHandleForReading.readDataToEndOfFile(), as: UTF8.self)
                .trimmingCharacters(in: .whitespacesAndNewlines)
            DispatchQueue.main.async {
                guard let self = self, self.connectionCheck === process else { return }
                self.connectionCheck = nil
                guard !self.pairing, !self.loggingOut else { return }
                self.setConnectionStatus(process.terminationStatus == 0 && !value.isEmpty ? value : "Status unavailable")
            }
        }
        connectionCheck = child
        do { try child.run() }
        catch {
            connectionCheck = nil
            setConnectionStatus("Status unavailable")
        }
    }

    @objc private func connectAccount() {
        guard !pairing, !loggingOut, connectionState == "Not connected" else { return }
        NSApp.activate(ignoringOtherApps: true)
        let dialog = NSAlert()
        dialog.messageText = "Connect to Dayora"
        dialog.informativeText = "Create a macOS connection code in Activity → Desktop agents, then paste it here."
        dialog.addButton(withTitle: "Connect")
        dialog.addButton(withTitle: "Open Dayora")
        dialog.addButton(withTitle: "Cancel")
        let codeView = PairingCodeView()
        dialog.accessoryView = codeView
        dialog.window.initialFirstResponder = codeView.field
        var validated: String?
        while validated == nil {
            let response = dialog.runModal()
            if response == .alertSecondButtonReturn { openDayora(); return }
            guard response == .alertFirstButtonReturn else { return }
            validated = codeView.validatedCode()
        }
        guard let code = validated else { return }
        pairing = true
        connectionCheck = nil
        setConnectionStatus("Connecting…")
        let child = Process()
        child.executableURL = recorder
        child.arguments = ["pair"]
        let pipe = Pipe()
        child.standardInput = pipe
        child.terminationHandler = { [weak self] process in
            DispatchQueue.main.async {
                guard let self = self else { return }
                self.pairing = false
                if process.terminationStatus == 0 {
                    self.setConnectionStatus("Connected")
                    self.stop { self.start() }
                } else {
                    self.refreshConnection()
                    self.alert("Could not connect", "Check the connection code and your internet connection, then try again.")
                }
            }
        }
        do {
            try child.run()
            try pipe.fileHandleForWriting.write(contentsOf: Data((code + "\n").utf8))
            try pipe.fileHandleForWriting.close()
        } catch {
            try? pipe.fileHandleForWriting.close()
            pairing = false
            refreshConnection()
            alert("Could not connect", error.localizedDescription)
        }
    }

    private func start() {
        guard agent == nil else { return }
        let child = Process()
        child.executableURL = recorder
        let log = home.appendingPathComponent("recording.log")
        if (try? Data().write(to: log, options: .atomic)) != nil,
           let output = try? FileHandle(forWritingTo: log) {
            try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: log.path)
            child.standardOutput = output
            child.standardError = output
        }
        child.terminationHandler = { [weak self] process in
            DispatchQueue.main.async {
                guard let self = self, self.agent === process else { return }
                self.agent = nil
                if let completed = self.afterStop {
                    self.afterStop = nil
                    completed()
                } else if process.terminationStatus != 0 {
                    self.alert("Recording stopped", "Reconnect your account or restart recording from the Dayora menu.")
                }
                self.updateRecordingMenu()
            }
        }
        do {
            try child.run()
            agent = child
            updateRecordingMenu()
        } catch {
            alert("Could not start recording", error.localizedDescription)
        }
    }

    private func stop(_ completion: @escaping () -> Void = {}) {
        guard let child = agent else { completion(); return }
        afterStop = completion
        updateRecordingMenu()
        child.interrupt()
    }

    @objc private func toggleRecording() {
        guard !loggingOut, afterStop == nil else { return }
        if agent != nil { stop() }
        else if FileManager.default.fileExists(atPath: home.appendingPathComponent("connection").path) { start() }
        else { connectAccount() }
    }

    private func updateStartup() {
        if #available(macOS 13.0, *) {
            startup.state = SMAppService.mainApp.status == .enabled ? .on : .off
            startup.isEnabled = true
        } else { startup.isEnabled = false }
    }

    @objc private func toggleLaunchAtLogin() {
        guard #available(macOS 13.0, *) else { return }
        do {
            if SMAppService.mainApp.status == .enabled { try SMAppService.mainApp.unregister() }
            else { try SMAppService.mainApp.register() }
        } catch { alert("Could not change Open at Login", error.localizedDescription) }
        updateStartup()
    }

    @objc private func logOut() {
        guard !pairing, !loggingOut, afterStop == nil else { return }
        let wasRecording = agent != nil
        let previousState = connectionState
        loggingOut = true
        connectionCheck = nil
        setConnectionStatus("Logging out…")
        stop { [weak self] in
            self?.revokeAccount(previousState, resume: wasRecording)
        }
    }

    private func revokeAccount(_ previousState: String, resume: Bool) {
        let child = Process()
        child.executableURL = recorder
        child.arguments = ["logout"]
        child.terminationHandler = { [weak self] process in
            DispatchQueue.main.async {
                guard let self = self else { return }
                self.loggingOut = false
                if process.terminationStatus == 0 {
                    self.setConnectionStatus("Not connected")
                } else {
                    self.logoutFailed(previousState, resume: resume)
                }
            }
        }
        do { try child.run() }
        catch { logoutFailed(previousState, resume: resume) }
    }

    private func logoutFailed(_ previousState: String, resume: Bool) {
        loggingOut = false
        setConnectionStatus(previousState)
        refreshConnection()
        if resume { start() }
        alert("Could not log out", "Make sure Dayora is reachable, then try again.")
    }

    @objc private func quit() {
        guard !loggingOut else { return }
        stop { NSApp.terminate(nil) }
    }
}

private func renderAppIcon(bundleIdentifier: String) -> String? {
    let workspace = NSWorkspace.shared
    let icon = NSRunningApplication.runningApplications(withBundleIdentifier: bundleIdentifier).first?.icon
        ?? workspace.urlForApplication(withBundleIdentifier: bundleIdentifier).map { workspace.icon(forFile: $0.path) }
    guard let icon,
          let bitmap = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: 48, pixelsHigh: 48,
            bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
            colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0),
          let context = NSGraphicsContext(bitmapImageRep: bitmap) else { return nil }
    NSGraphicsContext.saveGraphicsState()
    defer { NSGraphicsContext.restoreGraphicsState() }
    NSGraphicsContext.current = context
    let bounds = NSRect(x: 0, y: 0, width: 48, height: 48)
    context.cgContext.clear(bounds)
    icon.draw(in: bounds, from: .zero, operation: .sourceOver, fraction: 1)
    guard let data = bitmap.representation(using: .png, properties: [:]), data.count <= 16384 else { return nil }
    return data.base64EncodedString()
}

if CommandLine.arguments.count == 3 && CommandLine.arguments[1] == "--app-icon" {
    guard let png = renderAppIcon(bundleIdentifier: CommandLine.arguments[2]) else { exit(1) }
    print(png)
    exit(0)
}

let app = NSApplication.shared
let delegate = AgentMenu()
app.setActivationPolicy(.accessory)
app.delegate = delegate
app.run()
