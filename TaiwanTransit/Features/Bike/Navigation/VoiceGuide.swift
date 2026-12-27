import AVFoundation

/// 導航語音（測試時換成只記錄文字的版本）
@MainActor
protocol VoiceGuide: AnyObject {
    func say(_ text: String)
    func stop()
}

/// 挑導航用的系統語音：手機裡有下載高音質的台灣中文語音就用它，沒有就用系統預設的台灣中文語音
enum NavigationVoice {
    struct Option: Equatable {
        var id: String
        var language: String
        var quality: AVSpeechSynthesisVoiceQuality
    }

    static let language = "zh-TW"

    /// 音質比預設語音好的台灣中文語音；沒有更好的就是 nil（照系統預設）
    static func better(in options: [Option], than current: AVSpeechSynthesisVoiceQuality) -> Option? {
        options.filter { $0.language == language && $0.quality.rawValue > current.rawValue }
            .max { $0.quality.rawValue < $1.quality.rawValue }
    }

    static func current() -> AVSpeechSynthesisVoice? {
        let standard = AVSpeechSynthesisVoice(language: language)
        // 使用者自己錄的「個人聲音」不拿來報路
        let options = AVSpeechSynthesisVoice.speechVoices()
            .filter { !$0.voiceTraits.contains(.isPersonalVoice) }
            .map { Option(id: $0.identifier, language: $0.language, quality: $0.quality) }
        guard let best = better(in: options, than: standard?.quality ?? .default) else { return standard }
        return AVSpeechSynthesisVoice(identifier: best.id) ?? standard
    }
}

/// 用系統語音唸出導航指示：播放時把使用者正在聽的音樂調小聲，唸完恢復
@MainActor
final class SpeechVoiceGuide: NSObject, VoiceGuide, AVSpeechSynthesizerDelegate {
    private lazy var synthesizer: AVSpeechSynthesizer = {
        let s = AVSpeechSynthesizer()
        s.delegate = self
        return s
    }()
    /// 這趟導航用的語音（結束後清掉，下次會重新挑，剛下載的語音才用得到）
    private var voice: AVSpeechSynthesisVoice?

    func say(_ text: String) {
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .voicePrompt, options: [.duckOthers, .interruptSpokenAudioAndMixWithOthers])
        try? session.setActive(true)
        let utterance = AVSpeechUtterance(string: text)
        if voice == nil { voice = NavigationVoice.current() }
        utterance.voice = voice
        synthesizer.speak(utterance)
    }

    func stop() {
        synthesizer.stopSpeaking(at: .immediate)
        voice = nil
        release()
    }

    /// 還有下一句要唸時先不還給其他 App，音樂才不會忽大忽小
    private func release() {
        guard !synthesizer.isSpeaking else { return }
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) {
        Task { @MainActor in self.release() }
    }
}
