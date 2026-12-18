import UIKit

extension NSAttributedString {
    /// An SF Symbol, then text: the icon in a label or button title. Never an emoji as an icon (Tony, 2026-12-16):
    /// emoji look off-brand and differ across systems. The symbol is a template image, so it takes the text's color,
    /// including when a label's textColor changes later (dark mode).
    static func symbol(_ name: String, _ text: String, font: UIFont, color: UIColor? = nil) -> NSAttributedString {
        let s = NSMutableAttributedString()
        if let image = UIImage(systemName: name, withConfiguration: UIImage.SymbolConfiguration(font: font, scale: .small)) {
            let a = NSTextAttachment(image: image.withRenderingMode(.alwaysTemplate))
            s.append(NSAttributedString(attachment: a))
            s.append(NSAttributedString(string: "\u{2009}"))   // thin space
        }
        s.append(NSAttributedString(string: text))
        var attrs: [NSAttributedString.Key: Any] = [.font: font]
        if let color { attrs[.foregroundColor] = color }
        s.addAttributes(attrs, range: NSRange(location: 0, length: s.length))
        return s
    }
}
