/// The app's name, for every word that names it (the Android app's `AppInfo.NAME`). The home screen's name is the same text, set in `ios/App/Gallery.xcconfig`; a test holds the two equal.
public enum AppInfo {
    public static let name = "Photos"

    /// False while the name is a working name.
    public static let nameIsFinal = false
}
