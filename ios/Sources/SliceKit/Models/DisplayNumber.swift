import Foundation

/// A decimal for the screen, in the user's locale: "49,9" in German, "49.9" in English - what
/// Android's `String.format("%.1f", …)` gives through the default locale.
///
/// Display only. Anything a machine reads back (config overrides, G-code, printer commands, API
/// payloads) keeps `Locale(identifier: "en_US_POSIX")`: "1,5" does not parse as a float there.
public func displayDecimal(_ value: Double, digits: Int) -> String {
    String(format: "%.\(digits)f", locale: .current, value)
}

public func displayDecimal(_ value: Float, digits: Int) -> String {
    displayDecimal(Double(value), digits: digits)
}
