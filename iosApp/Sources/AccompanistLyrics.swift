import Shared
import SwiftUI
import UIKit

// A port of Android's Accompanist lyrics renderer (accompanist-lyrics-ui with Metrolist's settings):
// the followed line's top rests at the focus position, lines away from it blur and dim, words fill
// with a soft edge and rise as they are sung, long words swell and glow, breaks show breathing dots,
// duets sit on two sides and background vocals open under or over their line.

/// Android's Accompanist settings.
struct AccompanistStyle: Equatable {
    let fontSize: CGFloat
    let lineHeight: CGFloat
    let spacing: CGFloat
    let blur: Bool
    /// Android pixels per line of distance.
    let blurStrength: CGFloat
    let additive: Bool
    let sungOpacity: Double
    let focus: CGFloat
    let scrollSeconds: Double
    /// 0 waits for the resync button.
    let resumeSeconds: Double
    let agents: Bool
    /// Multiples of the romanization's 20 pt and the translation's 18 pt.
    let romanizationScale: CGFloat
    let translationScale: CGFloat

    @MainActor
    static var current: AccompanistStyle {
        let settings: AppSettings = AppSettings.shared
        return AccompanistStyle(
            fontSize: CGFloat(settings.float(FloatSetting.accompanistFontSize)),
            lineHeight: CGFloat(settings.float(FloatSetting.accompanistLineHeight)),
            spacing: CGFloat(settings.float(FloatSetting.accompanistItemSpacing)),
            blur: settings.isOn(BoolSetting.accompanistBlur),
            blurStrength: CGFloat(settings.float(FloatSetting.accompanistBlurStrength)),
            additive: settings.isOn(BoolSetting.accompanistAdditiveBlend),
            sungOpacity: Double(settings.float(FloatSetting.accompanistSungLineOpacity)),
            focus: CGFloat(settings.float(FloatSetting.accompanistFocusPosition)),
            scrollSeconds: Double(settings.float(FloatSetting.accompanistScrollDuration).rounded()) / 1000,
            resumeSeconds: Double(settings.float(FloatSetting.accompanistAutoResume).rounded()),
            agents: settings.isOn(BoolSetting.respectAgentPositioning),
            romanizationScale: CGFloat(settings.float(FloatSetting.lyricsRomanizationScale)),
            translationScale: CGFloat(settings.float(FloatSetting.lyricsTranslationScale))
        )
    }
}

// MARK: - Prepared lines

/// A piece of a line drawn on its own: a timed word or syllable, or in a line without word times a
/// word or a CJK character. Times are in ms, positions in points from the row's left edge.
struct AccompanistUnit {
    let text: String
    let start: Double
    let end: Double
    /// When the unit's source word or syllable starts: the unit rises from then.
    let rise: Double
    let x: CGFloat
    let width: CGFloat
    /// The peak extra scale of a long word's swell, 0 for none.
    let swell: CGFloat
    let glow: Bool
    let effectStart: Double
    let effectDuration: Double
    /// CJK words glow on one clock for the whole word.
    let glowStart: Double?
    /// The centre of the unit's word, which it swells about, from the unit's own left edge.
    let pivot: CGFloat
    /// Readings over the unit's kanji.
    let rubies: [AccompanistRuby]
    /// Its pronunciation under it while romanization is shown, from the unit's own left edge.
    let caption: String?
    let captionX: CGFloat
    let captionWidth: CGFloat
    /// A joined script's whole word, drawn from `shapedOffset` and cut to the unit, so its letters keep their joined shapes.
    let shaped: String?
    let shapedOffset: CGFloat
    /// Below 1 while a word changing row between a line's layouts fades out of one and into the other.
    var blend: CGFloat = 1

    func moved(to x: CGFloat, blend: CGFloat = 1) -> AccompanistUnit {
        var unit: AccompanistUnit = AccompanistUnit(text: text, start: start, end: end, rise: rise, x: x, width: width, swell: swell, glow: glow, effectStart: effectStart, effectDuration: effectDuration, glowStart: glowStart, pivot: pivot, rubies: rubies, caption: caption, captionX: captionX, captionWidth: captionWidth, shaped: shaped, shapedOffset: shapedOffset)
        unit.blend = blend
        return unit
    }
}

/// Furigana: `x` from its unit's left edge, centred over `base` points of text.
struct AccompanistRuby {
    let text: String
    let x: CGFloat
    let base: CGFloat
    let width: CGFloat
}

struct AccompanistRow {
    let units: [AccompanistUnit]
    /// The row as one text, for when none of its units moves on its own.
    let text: String
    let x: CGFloat
    let width: CGFloat
    let start: Double
    let sweepEnd: Double
    /// Room for furigana above it, and for captions under it.
    let ruby: Bool
    let captioned: Bool
    /// Below 1 while a row only one of a line's layouts has opens or closes.
    var reveal: CGFloat = 1
}

struct AccompanistText {
    let rows: [AccompanistRow]
    /// The font the units were measured in.
    let font: Font
    let fontSize: CGFloat
    let rowHeight: CGFloat
    /// The width of the fill's soft edge: an "M" of the line's font.
    let fade: CGFloat
    /// False for a line without word times: never dimmed, filled or lifted.
    let animated: Bool
    let rtl: Bool
    let width: CGFloat
    /// Where its rows wrap, and its romanization and translation with them: 80 % in a duet, as on Android.
    let layoutWidth: CGFloat
    let rubyFont: Font
    let rubyHeight: CGFloat
    let captionFont: Font
    /// 0 without word captions.
    let captionHeight: CGFloat
    /// The rows as laid out without the captions widening their words: Android's compact variant.
    var compactRows: [AccompanistRow]? = nil
    /// The fonts above, for the sung line's layers.
    var uiFont: UIFont = UIFont.systemFont(ofSize: 17)
    var rubyUIFont: UIFont = UIFont.systemFont(ofSize: 17)
    var captionUIFont: UIFont = UIFont.systemFont(ofSize: 17)

    /// Its words carry their own captions, which stand in for the line's romanization.
    var captioned: Bool {
        captionHeight > 0
    }

    /// Its height at rest, as AccompanistTextView lays it out.
    func height(captions: Bool, furigana: Bool) -> CGFloat {
        let rows: [AccompanistRow] = captions ? self.rows : compactRows ?? self.rows
        var height: CGFloat = 0
        for (index, row) in rows.enumerated() {
            let ruby: CGFloat = row.ruby && furigana ? rubyHeight : 0
            let gap: CGFloat = index < rows.count - 1 ? 8 : 0
            let caption: CGFloat = row.captioned && captions ? captionHeight + gap : 0
            height += ruby + rowHeight + caption
        }
        return height
    }

    /// The rows with the captions shown by `captions`, 0 to 1, as Android's LineVariantTransition: a word on the
    /// same row in both layouts slides between its places; one that changes row fades out of the one and into
    /// the other; a row only one layout has opens or closes its height.
    func rows(at captions: CGFloat) -> [AccompanistRow] {
        guard let compactRows, captions < 1 else { return rows }
        guard captions > 0 else { return compactRows }
        let p: CGFloat = captions
        func places(_ rows: [AccompanistRow]) -> (row: [Int], x: [CGFloat], start: [Int]) {
            var row: [Int] = []
            var x: [CGFloat] = []
            var start: [Int] = []
            for (index, each) in rows.enumerated() {
                start.append(row.count)
                for unit in each.units {
                    row.append(index)
                    x.append(each.x + unit.x)
                }
            }
            return (row, x, start)
        }
        let full: (row: [Int], x: [CGFloat], start: [Int]) = places(rows)
        let compact: (row: [Int], x: [CGFloat], start: [Int]) = places(compactRows)
        guard full.row.count == compact.row.count else { return rows }
        var bands: [AccompanistRow] = []
        for band in 0..<max(rows.count, compactRows.count) {
            let aligned: AccompanistRow? = band < rows.count ? rows[band] : nil
            let plain: AccompanistRow? = band < compactRows.count ? compactRows[band] : nil
            guard let some = aligned ?? plain else { continue }
            let x: CGFloat
            let width: CGFloat
            if let aligned, let plain {
                x = plain.x + (aligned.x - plain.x) * p
                width = plain.width + (aligned.width - plain.width) * p
            } else {
                x = some.x
                width = some.width
            }
            var units: [AccompanistUnit] = []
            if let aligned {
                for (offset, unit) in aligned.units.enumerated() {
                    let index: Int = full.start[band] + offset
                    if compact.row[index] == band {
                        units.append(unit.moved(to: compact.x[index] + (full.x[index] - compact.x[index]) * p - x))
                    } else {
                        units.append(unit.moved(to: full.x[index] - x, blend: p))
                    }
                }
            }
            if let plain {
                for (offset, unit) in plain.units.enumerated() {
                    let index: Int = compact.start[band] + offset
                    if full.row[index] != band {
                        units.append(unit.moved(to: compact.x[index] - x, blend: 1 - p))
                    }
                }
            }
            units.sort { (lhs: AccompanistUnit, rhs: AccompanistUnit) -> Bool in lhs.start < rhs.start }
            var row: AccompanistRow = AccompanistRow(
                units: units,
                text: some.text,
                x: x,
                width: width,
                start: units.map { (unit: AccompanistUnit) -> Double in unit.start }.min() ?? some.start,
                sweepEnd: units.map { (unit: AccompanistUnit) -> Double in unit.end }.max() ?? some.sweepEnd,
                ruby: (aligned?.ruby ?? false) || (plain?.ruby ?? false),
                captioned: (aligned?.captioned ?? false) || (plain?.captioned ?? false)
            )
            row.reveal = aligned == nil ? 1 - p : (plain == nil ? p : 1)
            bands.append(row)
        }
        return bands
    }
}

/// Background vocals, shown while they or their line are sung.
struct AccompanistVocal {
    let text: AccompanistText
    let visibleFrom: Double
    let visibleUntil: Double
    /// Opens upwards when it starts before its line.
    let fromBottom: Bool
    let rightAligned: Bool
    let romanization: String?
    let translation: String?
    /// Its index in its line's `background`, where its translation is read as it is now.
    let source: Int
}

/// One entry of the list: a line with its background vocals. `start` and `end` cover the vocals too.
struct AccompanistItem: Identifiable {
    let id: Int
    let lineStart: Double
    let start: Double
    let end: Double
    let rightAligned: Bool
    let text: AccompanistText
    let before: [AccompanistVocal]
    let after: [AccompanistVocal]
    let romanization: String?
    let translation: String?
}

enum AccompanistLayout {
    private static let vocalSize: CGFloat = 22

    static func items(lines: [LyricLine], width: CGFloat, fontSize: CGFloat, lineHeight: CGFloat, agents: Bool, captionSize: CGFloat = 20) -> [AccompanistItem] {
        let captionFont: UIFont = UIFont.systemFont(ofSize: captionSize, weight: .semibold)
        let sides: [Bool] = lines.map { (line: LyricLine) -> Bool in side(of: line, agents: agents) }
        // A song sung from both sides wraps every line at 80 %, which leaves the duet its stagger.
        let layoutWidth: CGFloat = sides.contains(true) && sides.contains(false) ? width * 0.8 : width
        return lines.indices.map { (index: Int) -> AccompanistItem in
            let line: LyricLine = lines[index]
            let right: Bool = sides[index]
            let start: Double = line.startSeconds * 1000
            let end: Double = line.endSeconds * 1000
            let main: AccompanistText = text(of: line, words: line.words, lead: 0, size: fontSize, rowHeight: fontSize * lineHeight, right: right, width: width, layoutWidth: layoutWidth, background: false, captionFont: captionFont)
            let wordStart: Double = (line.words.map { (word: LyricWord) -> Double in word.startSeconds }.min() ?? line.startSeconds) * 1000
            var before: [AccompanistVocal] = []
            var after: [AccompanistVocal] = []
            for (source, vocal) in line.background.enumerated().sorted(by: { $0.element.startSeconds < $1.element.startSeconds }) {
                let vocalRight: Bool = (agents && vocal.isEnd) != isRTL(vocal.text)
                let font: UIFont = LyricsFont.uiFont(size: vocalSize, text: vocal.text)
                let stripped: [LyricWord] = withoutParentheses(vocal.words)
                // Furigana counts from the words as written, before the first "(" went.
                let lead: Int = vocal.words.first?.text.hasPrefix("(") == true ? 1 : 0
                let prepared: AccompanistText = text(of: vocal, words: stripped, lead: lead, size: vocalSize, rowHeight: font.lineHeight, right: vocalRight, width: width, layoutWidth: layoutWidth, background: true, captionFont: captionFont)
                let vocalStart: Double = (vocal.words.map { (word: LyricWord) -> Double in word.startSeconds }.min() ?? vocal.startSeconds) * 1000
                let entry: AccompanistVocal = AccompanistVocal(
                    text: prepared,
                    visibleFrom: min(vocal.startSeconds * 1000, start),
                    visibleUntil: max(vocal.endSeconds * 1000, end),
                    fromBottom: vocal.startSeconds * 1000 < start,
                    rightAligned: vocalRight,
                    romanization: vocal.romanization,
                    translation: vocal.translation,
                    source: source
                )
                if vocalStart < wordStart {
                    before.append(entry)
                } else {
                    after.append(entry)
                }
            }
            let starts: [Double] = [start] + line.background.map { (vocal: LyricLine) -> Double in vocal.startSeconds * 1000 }
            let ends: [Double] = [end] + line.background.map { (vocal: LyricLine) -> Double in vocal.endSeconds * 1000 }
            return AccompanistItem(
                id: index,
                lineStart: start,
                start: starts.min() ?? start,
                end: ends.max() ?? end,
                rightAligned: right,
                text: main,
                before: before,
                after: after,
                romanization: line.romanization,
                translation: line.translation
            )
        }
    }

    /// True for the right side. Duets only move lines with word times; right-to-left text flips the side.
    private static func side(of line: LyricLine, agents: Bool) -> Bool {
        let rtl: Bool = isRTL(line.text)
        return line.words.isEmpty ? rtl : (agents && line.isEnd) != rtl
    }

    /// Android's stripParentheses for background vocals: one "(" off the first word, and the last word
    /// trimmed at its end and one ")" off it.
    static func withoutParentheses(_ words: [LyricWord]) -> [LyricWord] {
        words.indices.map { (index: Int) -> LyricWord in
            let word: LyricWord = words[index]
            var text: String = word.text
            if index == 0, text.hasPrefix("(") {
                text.removeFirst()
            }
            if index == words.count - 1 {
                while let last = text.last, last.isWhitespace {
                    text.removeLast()
                }
                if text.hasSuffix(")") {
                    text.removeLast()
                }
            }
            return LyricWord(text: text, startSeconds: word.startSeconds, endSeconds: word.endSeconds, phonetic: word.phonetic)
        }
    }

    private struct Piece {
        let text: String
        let start: Double
        let end: Double
        let phonetic: String?
        /// Where its text starts in the line's, in UTF-16 units, which furigana counts in.
        let source: Int
    }

    /// `lead`: how many UTF-16 units the first word lost to `withoutParentheses`, which furigana still counts.
    private static func text(of line: LyricLine, words: [LyricWord], lead: Int, size: CGFloat, rowHeight: CGFloat, right: Bool, width: CGFloat, layoutWidth: CGFloat, background: Bool, captionFont: UIFont, widen: Bool = true) -> AccompanistText {
        let font: UIFont = LyricsFont.uiFont(size: size, text: line.text)
        let animated: Bool = !words.isEmpty
        let lineStart: Double = line.startSeconds * 1000
        var pieces: [Piece] = []
        var source: Int = lead
        if animated {
            for word in words {
                pieces.append(Piece(text: word.text, start: word.startSeconds * 1000, end: word.endSeconds * 1000, phonetic: word.phonetic, source: source))
                source += word.text.utf16.count
            }
        } else {
            for token in tokens(of: line.text) {
                // A word wider than the row is cut between its characters, as Android's breakShapedUnit does.
                let parts: [String] = measure(trimmed(token), font) > layoutWidth ? token.map { String($0) } : [token]
                for part in parts {
                    pieces.append(Piece(text: part, start: lineStart, end: line.endSeconds * 1000, phonetic: nil, source: source))
                    source += part.utf16.count
                }
            }
        }
        let rtl: Bool = isRTL(line.text)
        let rubyFont: UIFont = LyricsFont.uiFont(size: size * 0.42, text: line.text)
        let rubies: [Int: [AccompanistRuby]] = furigana(line.furigana, pieces: pieces, lead: lead, font: font, rubyFont: rubyFont)
        let captionGap: CGFloat = measure(" ", captionFont)
        let captionWidths: [CGFloat] = pieces.map { (piece: Piece) -> CGFloat in piece.phonetic.map { measure($0, captionFont) } ?? 0 }
        // Words, as runs of pieces between the places a row may break. A captioned line's words are its captions'
        // (Android's caption per group): a caption or a space starts one, and the rest of that word stays in it,
        // Hangul included, so a word is never split across its reading.
        let breaks: Set<Int> = breakOffsets(pieces.map { (piece: Piece) -> String in piece.text }.joined())
        let captionedLine: Bool = pieces.contains { (piece: Piece) -> Bool in piece.phonetic != nil }
        var groups: [[Int]] = []
        for index in pieces.indices {
            let starts: Bool = captionedLine
                ? pieces[index].phonetic != nil || (index > 0 && pieces[index - 1].text.last?.isWhitespace == true)
                : breaks.contains(pieces[index].source - lead)
            if groups.isEmpty || starts {
                groups.append([index])
            } else {
                groups[groups.count - 1].append(index)
            }
        }
        var textInks: [CGFloat] = pieces.map { (piece: Piece) -> CGFloat in measure(trimmed(piece.text), font) }
        var advances: [CGFloat] = pieces.map { (piece: Piece) -> CGFloat in measure(piece.text, font) }
        var inks: [CGFloat] = textInks
        // A word wider than the row goes over several, cut between its pieces.
        groups = groups.flatMap { (group: [Int]) -> [[Int]] in
            var parts: [[Int]] = [[]]
            var width: CGFloat = 0
            for index in group {
                if !parts[parts.count - 1].isEmpty && width + inks[index] > layoutWidth {
                    parts.append([])
                    width = 0
                }
                parts[parts.count - 1].append(index)
                width += advances[index]
            }
            return parts
        }
        // Joined scripts are measured as the whole word, where their letters take their joined shapes;
        // each piece then shows its slice of the word.
        var shaped: Set<Int> = []
        for group in groups where group.count > 1 && joins(group.map { pieces[$0].text }.joined()) && group.allSatisfy({ pieces[$0].phonetic == nil }) {
            var prefix: String = ""
            var before: CGFloat = 0
            for index in group {
                prefix += pieces[index].text
                let through: CGFloat = measure(prefix, font)
                advances[index] = through - before
                textInks[index] = index == group[group.count - 1] ? measure(trimmed(prefix), font) - before : through - before
                inks[index] = textInks[index]
                before = through
                shaped.insert(index)
            }
        }
        // A caption wider than its word widens the word's place, at its end; word and caption start at its reading
        // edge, as on Android.
        if widen {
            for (g, group) in groups.enumerated() {
                guard let caption = group.first.map({ (index: Int) -> CGFloat in captionWidths[index] }), caption > 0 else { continue }
                let last: Int = group[group.count - 1]
                let before: CGFloat = group.dropLast().reduce(0) { $0 + advances[$1] }
                // A space between captions only when the next word has one too (Android's phoneticWordGap).
                let nextCaptioned: Bool = g + 1 < groups.count && captionWidths[groups[g + 1][0]] > 0
                advances[last] = max(advances[last], caption + (nextCaptioned ? captionGap : 0) - before)
                inks[last] = max(inks[last], caption - before)
            }
        }
        let groupAdvances: [CGFloat] = groups.map { (group: [Int]) -> CGFloat in group.reduce(0) { $0 + advances[$1] } }
        let groupInks: [CGFloat] = groups.indices.map { (g: Int) -> CGFloat in
            let last: Int = groups[g][groups[g].count - 1]
            return groupAdvances[g] - advances[last] + inks[last]
        }
        let rows: [Range<Int>] = balancedRows(advances: groupAdvances, inks: groupInks, maxWidth: layoutWidth)
        let prepared: [AccompanistRow] = rows.map { (range: Range<Int>) -> AccompanistRow in
            let rowWidth: CGFloat = range.isEmpty ? 0 : groupAdvances[range].reduce(0, +) - groupAdvances[range.upperBound - 1] + groupInks[range.upperBound - 1]
            var units: [AccompanistUnit] = []
            var cursor: CGFloat = 0
            for g in range {
                let group: [Int] = groups[g]
                let first: Piece = pieces[group[0]]
                let groupStart: Double = first.start
                let groupEnd: Double = group.map { pieces[$0].end }.max() ?? first.end
                let duration: Double = groupEnd - groupStart
                let groupText: String = trimmed(group.map { pieces[$0].text }.joined())
                let count: Int = groupText.count
                let cjk: Bool = groupText.contains(where: isCJK)
                let latin: Bool = !cjk && groupText.unicodeScalars.allSatisfy { (scalar: Unicode.Scalar) -> Bool in
                    !scalar.properties.isAlphabetic || scalar.value < 0x250 || (0x1E00...0x1EFF).contains(scalar.value)
                }
                let effects: Bool = animated && !background && duration >= 1000
                let swells: Bool = effects && latin && count > 1 && duration / Double(count) > 200
                let glows: Bool = swells || (effects && cjk)
                let effectDuration: Double = glows ? max(1, 0.8 * duration) : 700
                let intensity: Double = min(1, max(0, (duration - 200 * Double(count)) / 1000))
                let groupX: CGFloat = cursor
                let groupWidth: CGFloat = groupInks[g]
                let groupLeft: CGFloat = rtl ? rowWidth - groupX - groupWidth : groupX
                // Latin words are drawn letter by letter, each letter sung in an even share of its syllable's time.
                // CJK syllables rise character by character, as Android's CjkProfile has them.
                let perLetter: Bool = animated && (latin || cjk) && !rtl
                let shapedText: String = trimmed(group.map { pieces[$0].text }.joined())
                var parts: [(text: String, start: Double, end: Double, rise: Double, x: CGFloat, width: CGFloat, rubies: [AccompanistRuby], caption: String?, captionX: CGFloat, captionWidth: CGFloat, shaped: Bool)] = []
                for index in group {
                    let piece: Piece = pieces[index]
                    let end: Double = max(piece.end, piece.start)
                    if perLetter {
                        let letters: [Character] = Array(piece.text)
                        let firstLetter: Int? = letters.firstIndex { (letter: Character) -> Bool in !letter.isWhitespace }
                        let share: Double = end - piece.start
                        for (k, letter) in letters.enumerated() where !letter.isWhitespace {
                            // Placed by the width through the letter less its own advance, so that the kern pair
                            // with the letter before it ("T" and "o") stays as the whole word has it.
                            let through: CGFloat = measure(String(letters[...k]), font)
                            let before: CGFloat = through - measure(String(letter), font)
                            let letterStart: Double = piece.start + (share * Double(k) / Double(letters.count)).rounded(.down)
                            let readings: [AccompanistRuby] = (rubies[index] ?? []).filter { (ruby: AccompanistRuby) -> Bool in
                                before <= ruby.x + 0.5 && ruby.x + 0.5 < through
                            }.map { (ruby: AccompanistRuby) -> AccompanistRuby in
                                AccompanistRuby(text: ruby.text, x: ruby.x - before, base: ruby.base, width: ruby.width)
                            }
                            parts.append((
                                text: String(letter),
                                start: letterStart,
                                end: piece.start + (share * Double(k + 1) / Double(letters.count)).rounded(.down),
                                rise: cjk ? letterStart : piece.start,
                                x: cursor + before,
                                width: through - before,
                                rubies: readings,
                                caption: k == firstLetter ? piece.phonetic : nil,
                                captionX: 0,
                                captionWidth: k == firstLetter ? captionWidths[index] : 0,
                                shaped: false
                            ))
                        }
                    } else {
                        let x: CGFloat = rtl ? rowWidth - cursor - inks[index] : cursor
                        let inset: CGFloat = rtl ? inks[index] - textInks[index] : 0
                        parts.append((
                            text: trimmed(piece.text),
                            start: piece.start,
                            end: end,
                            rise: piece.start,
                            x: x + inset,
                            width: textInks[index],
                            rubies: rubies[index] ?? [],
                            caption: piece.phonetic,
                            captionX: (rtl ? inks[index] - captionWidths[index] : 0) - inset,
                            captionWidth: captionWidths[index],
                            shaped: shaped.contains(index)
                        ))
                    }
                    cursor += advances[index]
                }
                // Long words swell unit after unit over their first fifth, a ripple through the word.
                let staggered: Bool = swells && parts.count > 1
                for (k, part) in parts.enumerated() {
                    units.append(
                        AccompanistUnit(
                            text: part.text,
                            start: part.start,
                            end: part.end,
                            rise: part.rise,
                            x: part.x,
                            width: part.width,
                            swell: swells ? CGFloat(0.1 * intensity) : 0,
                            glow: glows,
                            effectStart: staggered ? groupStart + (duration - effectDuration) * Double(k) / Double(parts.count - 1) : part.rise,
                            effectDuration: effectDuration,
                            glowStart: cjk ? groupStart : nil,
                            pivot: groupLeft + groupWidth / 2 - part.x,
                            rubies: part.rubies,
                            caption: part.caption,
                            captionX: part.captionX,
                            captionWidth: part.captionWidth,
                            shaped: part.shaped ? shapedText : nil,
                            shapedOffset: groupLeft - part.x
                        )
                    )
                }
            }
            return AccompanistRow(
                units: units,
                text: trimmed(range.flatMap { (g: Int) -> [Int] in groups[g] }.map { (index: Int) -> String in pieces[index].text }.joined()),
                x: right ? width - rowWidth : 0,
                width: rowWidth,
                start: units.map { (unit: AccompanistUnit) -> Double in unit.start }.min() ?? lineStart,
                sweepEnd: units.map { (unit: AccompanistUnit) -> Double in unit.end }.max() ?? lineStart,
                ruby: units.contains { (unit: AccompanistUnit) -> Bool in !unit.rubies.isEmpty },
                captioned: units.contains { (unit: AccompanistUnit) -> Bool in unit.caption != nil }
            )
        }
        var compactRows: [AccompanistRow]?
        if widen && pieces.contains(where: { (piece: Piece) -> Bool in piece.phonetic != nil }) {
            let compact: [AccompanistRow] = text(of: line, words: words, lead: lead, size: size, rowHeight: rowHeight, right: right, width: width, layoutWidth: layoutWidth, background: background, captionFont: captionFont, widen: false).rows
            let count: (([AccompanistRow]) -> Int) = { (rows: [AccompanistRow]) -> Int in rows.reduce(0) { $0 + $1.units.count } }
            compactRows = count(compact) == count(prepared) ? compact : nil
        }
        return AccompanistText(
            rows: prepared,
            font: Font(font as CTFont),
            fontSize: size,
            rowHeight: rowHeight,
            fade: measure("M", font),
            animated: animated,
            rtl: rtl,
            width: width,
            layoutWidth: layoutWidth,
            rubyFont: Font(rubyFont as CTFont),
            rubyHeight: rubies.isEmpty ? 0 : rubyFont.lineHeight,
            captionFont: Font(captionFont as CTFont),
            captionHeight: pieces.contains { (piece: Piece) -> Bool in piece.phonetic != nil } ? captionFont.lineHeight + 4 : 0,
            compactRows: compactRows,
            uiFont: font,
            rubyUIFont: rubyFont,
            captionUIFont: captionFont
        )
    }

    /// Each reading on the piece its kanji start in, from that piece's left edge; a reading may reach
    /// over the next pieces, as one over a word split into characters does.
    private static func furigana(_ readings: [LyricRuby], pieces: [Piece], lead: Int, font: UIFont, rubyFont: UIFont) -> [Int: [AccompanistRuby]] {
        guard !readings.isEmpty else { return [:] }
        let joined: NSString = pieces.map { (piece: Piece) -> String in piece.text }.joined() as NSString
        var result: [Int: [AccompanistRuby]] = [:]
        for reading in readings {
            let start: Int = Int(reading.start)
            let end: Int = Int(reading.end)
            guard let index = pieces.firstIndex(where: { (piece: Piece) -> Bool in piece.source <= start && start < piece.source + piece.text.utf16.count }),
                  end > start, end - lead <= joined.length else { continue }
            let piece: Piece = pieces[index]
            let text: NSString = piece.text as NSString
            let leading: Int = piece.text.utf16.count - piece.text.drop(while: { (character: Character) -> Bool in character.isWhitespace }).utf16.count
            let before: String = text.substring(with: NSRange(location: leading, length: max(0, start - piece.source - leading)))
            let base: String = joined.substring(with: NSRange(location: start - lead, length: end - start))
            result[index, default: []].append(
                AccompanistRuby(text: reading.reading, x: measure(before, font), base: measure(base, font), width: measure(reading.reading, rubyFont))
            )
        }
        return result
    }

    /// Breaks that keep the rows' widths even, as Android does: the least sum of the squared room left
    /// on each row, the last one included. A word too wide for a row gets a row of its own.
    static func balancedRows(advances: [CGFloat], inks: [CGFloat], maxWidth: CGFloat) -> [Range<Int>] {
        let count: Int = advances.count
        guard count > 0 else { return [] }
        var best: [Double] = Array(repeating: Double.infinity, count: count + 1)
        var from: [Int] = Array(repeating: 0, count: count + 1)
        best[0] = 0
        for end in 1...count {
            var width: CGFloat = inks[end - 1]
            var start: Int = end - 1
            while start >= 0 {
                if width > maxWidth && end - start > 1 {
                    break
                }
                let room: Double = Double(maxWidth - width)
                let cost: Double = best[start] + (width > maxWidth ? 1e9 : room * room)
                if cost < best[end] {
                    best[end] = cost
                    from[end] = start
                }
                start -= 1
                if start >= 0 {
                    width += advances[start]
                }
            }
        }
        var rows: [Range<Int>] = []
        var end: Int = count
        while end > 0 {
            rows.insert(from[end]..<end, at: 0)
            end = from[end]
        }
        return rows
    }

    /// The fill's centre along a row at `time`: it runs through each unit while it is sung and rests
    /// at the far edge of the last one between them.
    static func sweepCentre(of row: AccompanistRow, at time: Double, fade: CGFloat, rtl: Bool) -> CGFloat {
        let units: [AccompanistUnit] = row.units
        guard !units.isEmpty else { return 0 }
        let index: Int = units.lastIndex { (unit: AccompanistUnit) -> Bool in unit.start <= time } ?? 0
        let unit: AccompanistUnit = units[index]
        let progress: Double = unit.end <= unit.start
            ? (time >= unit.start ? 1 : 0)
            : min(1, max(0, (time - unit.start) / (unit.end - unit.start)))
        let direction: CGFloat = rtl ? -1 : 1
        let from: CGFloat = (rtl ? unit.x + unit.width : unit.x) - (index == 0 ? direction * fade / 2 : 0)
        let to: CGFloat = (rtl ? unit.x : unit.x + unit.width) + (index == units.count - 1 ? direction * fade / 2 : 0)
        return from + (to - from) * CGFloat(progress)
    }

    /// As Android's captionSweep: each caption fills across its own width over its word's time.
    static func captionSweepCentre(of row: AccompanistRow, at time: Double, fade: CGFloat, rtl: Bool) -> CGFloat {
        // A caption is timed over its whole word: from its unit to the last before the next caption.
        var spans: [(unit: AccompanistUnit, end: Double)] = []
        for unit in row.units {
            if unit.caption != nil {
                spans.append((unit, unit.end))
            } else if !spans.isEmpty {
                spans[spans.count - 1].end = max(spans[spans.count - 1].end, unit.end)
            }
        }
        guard !spans.isEmpty else { return sweepCentre(of: row, at: time, fade: fade, rtl: rtl) }
        let index: Int = spans.lastIndex { (span: (unit: AccompanistUnit, end: Double)) -> Bool in span.unit.start <= time } ?? 0
        let unit: AccompanistUnit = spans[index].unit
        let end: Double = spans[index].end
        let progress: Double = end <= unit.start
            ? (time >= unit.start ? 1 : 0)
            : min(1, max(0, (time - unit.start) / (end - unit.start)))
        let left: CGFloat = unit.x + unit.captionX
        let direction: CGFloat = rtl ? -1 : 1
        let from: CGFloat = (rtl ? left + unit.captionWidth : left) - (index == 0 ? direction * fade / 2 : 0)
        let to: CGFloat = (rtl ? left : left + unit.captionWidth) + (index == spans.count - 1 ? direction * fade / 2 : 0)
        return from + (to - from) * CGFloat(progress)
    }

    /// The pieces of a line without word times: the text between the places a row may break.
    private static func tokens(of text: String) -> [String] {
        let utf16: [UInt16] = Array(text.utf16)
        let cuts: [Int] = ([0, utf16.count] + breakOffsets(text).filter { (offset: Int) -> Bool in offset > 0 && offset < utf16.count }).sorted()
        return zip(cuts, cuts.dropFirst()).compactMap { (from: Int, to: Int) -> String? in
            to > from ? String(utf16CodeUnits: Array(utf16[from..<to]), count: to - from) : nil
        }
    }

    /// Where a row may break, in UTF-16 units: ICU's line breaking, as Android's LineBreakBoundaries has
    /// it, which knows CJK punctuation and the scripts written without spaces (Thai, Lao, Khmer, Myanmar).
    private static func breakOffsets(_ text: String) -> Set<Int> {
        let string: CFString = text as CFString
        guard let tokenizer = CFStringTokenizerCreate(nil, string, CFRangeMake(0, CFStringGetLength(string)), kCFStringTokenizerUnitLineBreak, nil) else {
            return []
        }
        var offsets: Set<Int> = []
        while !CFStringTokenizerAdvanceToNextToken(tokenizer).isEmpty {
            offsets.insert(CFStringTokenizerGetCurrentTokenRange(tokenizer).location)
        }
        return offsets
    }

    /// Scripts whose letters change shape with their neighbours: Arabic, the Indic and Southeast Asian
    /// scripts, Tibetan and Hangul jamo.
    private static func joins(_ text: String) -> Bool {
        text.unicodeScalars.contains { (scalar: Unicode.Scalar) -> Bool in
            let value: UInt32 = scalar.value
            return (0x0600...0x08FF).contains(value) || (0xFB50...0xFDFF).contains(value) || (0xFE70...0xFEFF).contains(value)
                || (0x0900...0x0DFF).contains(value) || (0x0E00...0x0FFF).contains(value) || (0x1000...0x109F).contains(value)
                || (0x1100...0x11FF).contains(value) || (0x1780...0x17FF).contains(value)
        }
    }

    /// Han, kana and CJK punctuation, which may break anywhere. Hangul keeps its words whole.
    private static func isCJK(_ character: Character) -> Bool {
        character.unicodeScalars.contains { (scalar: Unicode.Scalar) -> Bool in
            (0x3000...0x30FF).contains(scalar.value) || (0x3400...0x4DBF).contains(scalar.value)
                || (0x4E00...0x9FFF).contains(scalar.value) || (0xF900...0xFAFF).contains(scalar.value)
        }
    }

    /// By the first letter: Hebrew, Arabic and the scripts around them run right to left.
    static func isRTL(_ text: String) -> Bool {
        guard let letter = text.unicodeScalars.first(where: { (scalar: Unicode.Scalar) -> Bool in scalar.properties.isAlphabetic }) else {
            return false
        }
        return (0x0590...0x08FF).contains(letter.value) || (0xFB1D...0xFDFF).contains(letter.value) || (0xFE70...0xFEFF).contains(letter.value)
    }

    private static func trimmed(_ text: String) -> String {
        text.trimmingCharacters(in: CharacterSet.whitespaces)
    }

    private static func measure(_ text: String, _ font: UIFont) -> CGFloat {
        (text as NSString).size(withAttributes: [NSAttributedString.Key.font: font]).width
    }
}

// MARK: - Focus

/// A break of more than five seconds, before the first line or between two, shown as breathing dots
/// at the top of the line that follows it.
struct AccompanistBreak: Equatable {
    let item: Int
    let start: Double
    let end: Double
}

/// The lines being sung at a moment, and the one the list follows: the first of them, or in a break
/// the next line, or after the last line the last one.
struct AccompanistFocus: Equatable {
    var focused: [Int] = []
    var target: Int = 0
    var dots: AccompanistBreak?

    private static let breakMs: Double = 5000

    init() {}

    /// `origin` is when the song starts, in ms: later than 0 for one inside a long video.
    init(items: [AccompanistItem], time: Double, origin: Double = 0) {
        focused = items.filter { (item: AccompanistItem) -> Bool in item.end > item.start && item.start <= time && time < item.end }
            .map { (item: AccompanistItem) -> Int in item.id }
        let next: AccompanistItem? = items.first(where: { (item: AccompanistItem) -> Bool in item.start > time })
        target = focused.first ?? next?.id ?? max(0, items.count - 1)
        guard let first = items.first else { return }
        if first.start - origin > AccompanistFocus.breakMs, time >= origin, time < first.start {
            dots = AccompanistBreak(item: 0, start: origin, end: first.start)
            return
        }
        for index in items.indices.dropFirst() {
            let start: Double = items[index - 1].end
            let end: Double = items[index].start
            if end - start > AccompanistFocus.breakMs, start <= time, time < end {
                dots = AccompanistBreak(item: index, start: start, end: end)
                return
            }
        }
    }

    /// The next time after `time` at which the focus can change.
    static func nextBoundary(of items: [AccompanistItem], after time: Double) -> Double {
        var next: Double = Double.infinity
        for item in items {
            if item.start > time {
                next = min(next, item.start)
            }
            if item.end > time {
                next = min(next, item.end)
            }
        }
        return next
    }
}

/// The playback position in ms between the player's reports, which come twice a second. Small steps
/// back are held, as on Android, unless the player says it jumped (a seek or a track change).
/// Not observable on purpose: lines read it once a frame.
@MainActor
final class AccompanistClock {
    private var position: Double = 0
    private var reported: Date = Date.distantPast
    private var running: Bool = false
    private var shown: Int64 = 0
    private var jump: Bool = true
    private var last: Double = 0
    private var lastDate: Date = Date.distantPast

    func report(seconds: Double, running: Bool, jump: Bool) {
        // Before the check below: a seek to where the player already was is still followed.
        if jump {
            self.jump = true
        }
        guard seconds * 1000 != position || running != self.running else { return }
        position = seconds * 1000
        self.running = running
        reported = Date.now
    }

    /// The player's own clock, which follows its speed and needs no guessing between the twice-a-second
    /// reports. Without it (a Connect device, a load) runs on from the last report, for at most a second.
    func ms(at date: Date) -> Double {
        let candidate: Int64
        if let scrub: Double = NowPlayingSession.shared.scrubSeconds {
            candidate = Int64((scrub * 1000).rounded())
            jump = true
        } else if let live: KotlinDouble = IosPlayer.shared.framePositionSeconds {
            candidate = Int64((live.doubleValue * 1000).rounded())
        } else {
            let elapsed: Double = running ? min(1, max(0, date.timeIntervalSince(reported))) : 0
            candidate = Int64((position + elapsed * 1000).rounded())
        }
        shown = AccompanistKt.heldPosition(previous: shown, candidate: candidate, jump: jump)
        jump = false
        return Double(shown)
    }

    /// The position now, and whether it got there unlike playback would: Android takes a step back of
    /// over 1 ms or ahead of over 600 ms as a seek.
    func step() -> (time: Double, seek: Bool) {
        let now: Date = Date.now
        let time: Double = ms(at: now)
        let expected: Double = last + (running ? now.timeIntervalSince(lastDate) * 1000 : 0)
        let seek: Bool = time < last - 1 || time - expected > 600
        last = time
        lastDate = now
        return (time, seek)
    }
}

// MARK: - Scrolling

/// Compose's FastOutSlowInEasing, cubic-bezier(0.4, 0, 0.2, 1).
private enum AccompanistEasing {
    static func value(_ x: Double) -> Double {
        bezier(parameter(x), 0, 1)
    }

    /// dy/dx at `x`.
    static func slope(_ x: Double) -> Double {
        let s: Double = parameter(x)
        return derivative(s, 0, 1) / max(1e-9, derivative(s, 0.4, 0.2))
    }

    private static func parameter(_ x: Double) -> Double {
        // x(s) only grows, so halving finds s to well under a millionth.
        var low: Double = 0
        var high: Double = 1
        for _ in 0..<24 {
            let mid: Double = (low + high) / 2
            if bezier(mid, 0.4, 0.2) < x {
                low = mid
            } else {
                high = mid
            }
        }
        return (low + high) / 2
    }

    private static func bezier(_ s: Double, _ p1: Double, _ p2: Double) -> Double {
        3 * (1 - s) * (1 - s) * s * p1 + 3 * (1 - s) * s * s * p2 + s * s * s
    }

    private static func derivative(_ s: Double, _ p1: Double, _ p2: Double) -> Double {
        3 * (1 - s) * (1 - s) * p1 + 6 * (1 - s) * s * (p2 - p1) + 3 * s * s * (1 - p2)
    }
}

/// Android's follow tween: always `duration` long. A tween that replaces a running one starts at its
/// velocity, through a correction that is gone by the end (LyricsFollowRetargetSpec).
private struct AccompanistLeader {
    var from: Double
    var to: Double
    let start: CFTimeInterval
    let duration: Double
    let carry: Double

    init(from: Double, to: Double, start: CFTimeInterval, duration: Double, velocity: Double) {
        self.from = from
        self.to = to
        self.start = start
        self.duration = max(0.001, duration)
        carry = velocity - (to - from) * AccompanistEasing.slope(0) / self.duration
    }

    func done(at time: CFTimeInterval) -> Bool {
        time - start >= duration
    }

    func value(at time: CFTimeInterval) -> Double {
        let u: Double = progress(at: time)
        return from + (to - from) * AccompanistEasing.value(u) + carry * duration * u * (1 - u) * (1 - u)
    }

    /// In points a second.
    func velocity(at time: CFTimeInterval) -> Double {
        let u: Double = progress(at: time)
        return (to - from) * AccompanistEasing.slope(u) / duration + carry * (1 - u) * (1 - 3 * u)
    }

    private func progress(at time: CFTimeInterval) -> Double {
        min(1, max(0, (time - start) / duration))
    }
}

/// Finds the UIScrollView a SwiftUI ScrollView is drawn with, from inside its content.
private struct AccompanistScrollViewProbe: UIViewRepresentable {
    let found: (UIScrollView) -> Void

    func makeUIView(context: Context) -> Probe {
        let probe: Probe = Probe()
        probe.found = found
        probe.isUserInteractionEnabled = false
        return probe
    }

    func updateUIView(_ uiView: Probe, context: Context) {}

    final class Probe: UIView {
        var found: ((UIScrollView) -> Void)?

        override func didMoveToWindow() {
            super.didMoveToWindow()
            var view: UIView? = superview
            while let current = view {
                if let scrollView = current as? UIScrollView {
                    found?(scrollView)
                    return
                }
                view = current.superview
            }
        }
    }
}

/// Calls back once a display frame.
@MainActor
private final class AccompanistFrames: NSObject {
    private let tick: @MainActor (CFTimeInterval) -> Void

    init(_ tick: @escaping @MainActor (CFTimeInterval) -> Void) {
        self.tick = tick
    }

    @objc func step(_ link: CADisplayLink) {
        tick(link.targetTimestamp)
    }
}

/// Android's follow scroll (LyricsLazyListState) and the springs the lines after the followed ones
/// trail on (LyricsScrollChainState), run by one display link while either moves. Positions are the
/// scroll offset, at which the top of the line at that height rests at the focus position.
/// How far one line is drawn below its place: one box a line, so that a trail frame redraws only the lines it moves.
@MainActor
@Observable
final class AccompanistOffset {
    var y: CGFloat = 0
}

@MainActor
@Observable
final class AccompanistScroller {
    /// The lines that are built, as Android composes only its visible items: those by the screen, and those by
    /// where the list is going. The others are gaps as tall as estimated. Every line of the song built is what
    /// each switch of the captions, each touch and each frame had to go through (352441e: a switch took 78 to 96 ms).
    private(set) var built: Range<Int> = 0..<0
    private(set) var ahead: Range<Int> = 0..<0
    /// The lines the list has built, as it last told: it builds and takes down what is asked only when it is
    /// next drawn, and until then its lines are as tall as they were.
    @ObservationIgnored private var rendered: [Range<Int>] = []

    @ObservationIgnored private var offsets: [AccompanistOffset] = []
    /// The list's own scroll view: following moves it directly, so a scroll frame is not a SwiftUI update of every line.
    @ObservationIgnored weak var scrollView: UIScrollView?
    /// Until then a change of the lines' heights moves the list at once, keeping the focused line where it is.
    @ObservationIgnored private var holdUntil: CFTimeInterval = 0

    /// Sets the scroll view's offset.
    @ObservationIgnored var scroll: (CGFloat) -> Void = { (_: CGFloat) in }
    /// The scroll view's offset as it reports it, where a follow starts from after the user scrolled.
    @ObservationIgnored var live: CGFloat = 0 {
        didSet {
            if fromLive {
                place()
            }
        }
    }
    /// Waits to follow again after the user scrolled.
    @ObservationIgnored var resume: Task<Void, Never>?

    @ObservationIgnored private var heights: [CGFloat] = []
    /// What the lines are as tall as at rest: Android's estimatedHeightPx.
    @ObservationIgnored private var estimates: [CGFloat] = []
    @ObservationIgnored private var spacing: CGFloat = 0
    @ObservationIgnored private var viewport: CGFloat = 0
    @ObservationIgnored private var anchor: CGFloat = 0
    @ObservationIgnored private var duration: Double = 0.65
    @ObservationIgnored private var target: Int?
    @ObservationIgnored private var destination: Double?
    @ObservationIgnored private var leader: AccompanistLeader?
    @ObservationIgnored private var value: Double = 0
    /// Until the next follow, a change of layout moves the list at once rather than by a tween.
    @ObservationIgnored private var snapping: Bool = true
    /// After the user scrolled, the next tween starts from where they left the list.
    @ObservationIgnored private var fromLive: Bool = true
    @ObservationIgnored private var base: Double = 0
    @ObservationIgnored private var positions: [Double] = []
    @ObservationIgnored private var velocities: [Double] = []
    @ObservationIgnored private var focusEnd: Int = 0
    @ObservationIgnored private var trailing: Bool = false
    @ObservationIgnored private var link: CADisplayLink?
    @ObservationIgnored private var lastFrame: CFTimeInterval = 0

    private static let threshold: Double = 0.5
    private static let keepAlive: CGFloat = 100

    func offset(of index: Int) -> CGFloat {
        index < offsets.count ? offsets[index].y : 0
    }

    /// Captions, furigana or a translation opening or closing: as Android's preserveFollowAnchorForContentChange,
    /// the lines move around the focused one rather than the focused one moving.
    func hold(for seconds: Double) {
        holdUntil = CACurrentMediaTime() + seconds
    }

    /// A new layout's lines are as tall as estimated until they are drawn. The built ones only report heights
    /// that change, so they keep theirs.
    func reset(heights estimates: [CGFloat]) {
        heights = estimates.indices.map { (row: Int) -> CGFloat in
            row < heights.count && isRendered(row) ? heights[row] : estimates[row]
        }
        self.estimates = estimates
        leader = nil
        target = nil
        destination = nil
        resetTrail()
    }

    /// The gaps' heights, which change as captions are switched or a translation arrives.
    func estimate(_ estimates: [CGFloat]) {
        self.estimates = estimates
        fill()
        place()
    }

    /// The list has built `lines` and no others: those are gaps now.
    func drew(_ lines: [Range<Int>]) {
        rendered = lines
        fill()
        place()
    }

    private func isRendered(_ row: Int) -> Bool {
        rendered.contains { (lines: Range<Int>) -> Bool in lines.contains(row) }
    }

    func configure(viewport: CGFloat, anchor: CGFloat, spacing: CGFloat, duration: Double) {
        self.viewport = viewport
        self.anchor = anchor
        self.spacing = spacing
        self.duration = duration
    }

    func setHeight(_ height: CGFloat, of index: Int) {
        // A line's parts add up to its estimate but for the last bits.
        guard index < heights.count, abs(heights[index] - height) > 0.01 else { return }
        var bottom: CGFloat = heights[index]
        for row in 0..<index {
            bottom += heights[row] + spacing
        }
        let lift: CGFloat = bottom <= CGFloat(position) - anchor ? height - heights[index] : 0
        heights[index] = height
        layoutChanged(lift: Double(lift))
        place()
    }

    /// Puts line `index` at the focus position at once; -1 for none.
    func jump(index: Int, end: Int) {
        defer { place() }
        leader = nil
        focusEnd = max(0, end)
        snapping = true
        guard index >= 0, index < heights.count else {
            target = nil
            destination = nil
            return
        }
        target = index
        snap(to: destination(of: index))
    }

    /// Follows line `index`, -1 to stop following, with the lines through `end` moving as one.
    func follow(index: Int, end: Int) {
        defer { place() }
        snapping = false
        let now: CFTimeInterval = CACurrentMediaTime()
        let velocity: Double = leader?.velocity(at: now) ?? 0
        if end >= 0, end != focusEnd {
            focusAt(end, velocity: velocity)
        }
        guard index >= 0, index < heights.count else {
            cancel()
            return
        }
        if heights.prefix(index + 1).contains(0) {
            // Not laid out yet: placed as soon as it is, rather than tweened from the top.
            jump(index: index, end: end)
            return
        }
        target = index
        let next: Double = destination(of: index)
        if destination.map({ (old: Double) -> Bool in abs(next - old) >= AccompanistScroller.threshold }) ?? true {
            start(to: next, velocity: velocity, now: now)
        }
        destination = next
    }

    /// The user took the list: the follow stops where it is; trailing lines settle.
    func cancel() {
        leader = nil
        target = nil
        destination = nil
        fromLive = true
        place()
    }

    func stop() {
        link?.invalidate()
        link = nil
        lastFrame = 0
    }

    /// Off screen: nothing is left moving or displaced for when the list comes back.
    func pause() {
        stop()
        leader = nil
        resetTrail()
    }

    /// The lines within a quarter of the view's height of it once the list rests on `index`: only
    /// these are blurred, as on Android.
    func near(_ index: Int) -> Range<Int> {
        guard index < heights.count else { return 0..<0 }
        return rows(by: destination(of: index), drawn: false)
    }

    /// The lines within a quarter of the view's height of the screen with the list at `position`; with
    /// `drawn`, also those a trail draws on the screen away from their places.
    private func rows(by position: Double, drawn: Bool) -> Range<Int> {
        guard viewport > 0 else { return 0..<0 }
        let screen: CGFloat = CGFloat(position) - anchor
        let low: CGFloat = screen - viewport / 4
        let high: CGFloat = screen + viewport * 5 / 4
        var top: CGFloat = 0
        var first: Int = heights.count
        var last: Int = -1
        for row in heights.indices {
            let bottom: CGFloat = top + heights[row]
            let y: CGFloat = drawn && row < positions.count ? CGFloat(base - positions[row]) : 0
            let seen: Bool = y != 0 && bottom + y >= screen && top + y <= screen + viewport
            // A built line stays until it is clearly out: one on the edge would be built and taken down in turns.
            let slack: CGFloat = built.contains(row) || ahead.contains(row) ? 1 : 0
            if seen || (bottom >= low - slack && top <= high + slack) {
                first = min(first, row)
                last = row
            }
            top = bottom + spacing
        }
        return first <= last ? first..<(last + 1) : 0..<0
    }

    /// Where the list is: where the user left it, or where the follow has it.
    private var position: Double {
        guard fromLive else { return value }
        // From the view itself, which reports a move made here only later: a line would be built and taken
        // down in turns as the list was moved by what its height was off by.
        return Double(scrollView.map { (view: UIScrollView) -> CGFloat in view.contentOffset.y + view.adjustedContentInset.top } ?? live)
    }

    /// Builds the lines by the screen and by where the list is going.
    func place() {
        let now: Range<Int> = PerfMonitor.shared.off == PerfEffect.lines ? heights.indices : rows(by: position, drawn: true)
        let next: Range<Int> = target.map { (index: Int) -> Range<Int> in near(index) } ?? 0..<0
        guard now != built || next != ahead else { return }
        built = now
        ahead = next
        Perf.lines = (built: now.count + next.count - now.clamped(to: next).count, all: heights.count)
    }

    /// The lines the list has not built are gaps as tall as estimated.
    private func fill() {
        let screen: CGFloat = CGFloat(position) - anchor
        var top: CGFloat = 0
        var lift: CGFloat = 0
        for row in heights.indices {
            let bottom: CGFloat = top + heights[row]
            if row < estimates.count, heights[row] != estimates[row], !isRendered(row) {
                if bottom <= screen {
                    lift += estimates[row] - heights[row]
                }
                heights[row] = estimates[row]
            }
            top = bottom + spacing
        }
        layoutChanged(lift: Double(lift))
    }

    private func destination(of index: Int) -> Double {
        var top: CGFloat = 0
        for row in 0..<index {
            top += heights[row] + spacing
        }
        return min(Double(top), maxPosition)
    }

    /// The content is the anchor's room, the lines, and the view's height and 100 pt below them.
    private var maxPosition: Double {
        let lines: CGFloat = heights.reduce(0, +) + spacing * CGFloat(max(0, heights.count - 1))
        return Double(max(0, anchor + lines + AccompanistScroller.keepAlive))
    }

    /// `lift` is how much the lines above the screen grew: nothing is seen to grow there, so the list moves by
    /// as much at once.
    private func layoutChanged(lift: Double) {
        guard let target, let old = destination else {
            // No line is followed: the lines on the screen stay where they are, as Android's list holds its first.
            // Not through setContentOffset(_:animated:), which would stop the user's scroll.
            if lift != 0 {
                scrollView?.contentOffset.y += CGFloat(lift)
            }
            return
        }
        if lift != 0 {
            shift(by: lift)
        }
        let next: Double = destination(of: target)
        guard abs(next - old - lift) >= AccompanistScroller.threshold else {
            destination = old + lift
            return
        }
        destination = next
        if snapping {
            snap(to: next)
        } else if CACurrentMediaTime() < holdUntil {
            shift(by: next - old - lift)
        } else {
            let now: CFTimeInterval = CACurrentMediaTime()
            start(to: next, velocity: leader?.velocity(at: now) ?? 0, now: now)
        }
    }

    /// As Android's compensateContentHeightChange: the list moves by as much as the lines above the followed one
    /// grew, and a tween on its way goes on from there. Snapping to the line put the list at the tween's end,
    /// and the tween's next frame put it back: the lines jumped when captions were switched while a song played.
    private func shift(by delta: Double) {
        value += delta
        base += delta
        positions = positions.map { (p: Double) -> Double in p + delta }
        leader?.from += delta
        leader?.to += delta
        scroll(CGFloat(value))
    }

    private func snap(to position: Double) {
        destination = position
        value = position
        base = position
        fromLive = false
        resetTrail()
        scroll(CGFloat(position))
    }

    private func start(to position: Double, velocity: Double, now: CFTimeInterval) {
        if leader == nil && fromLive {
            fromLive = false
            let from: Double = Double(live)
            let shift: Double = from - base
            base = from
            positions = positions.map { (p: Double) -> Double in p + shift }
            value = from
        }
        leader = AccompanistLeader(from: value, to: position, start: now, duration: duration, velocity: velocity)
        run()
    }

    // MARK: Trailing lines

    private func resetTrail() {
        positions = Array(repeating: base, count: heights.count)
        velocities = Array(repeating: 0, count: heights.count)
        trailing = false
        if offsets.count != heights.count {
            offsets = heights.indices.map { (_: Int) -> AccompanistOffset in AccompanistOffset() }
        }
        for offset in offsets where offset.y != 0 {
            offset.y = 0
        }
    }

    /// A line that stops moving with the scroll keeps its speed, and one that starts loses it.
    private func focusAt(_ end: Int, velocity: Double) {
        for row in velocities.indices {
            let was: Bool = row <= focusEnd
            let now: Bool = row <= end
            if was && !now {
                velocities[row] += velocity
            } else if !was && now {
                velocities[row] -= velocity
            }
        }
        focusEnd = end
    }

    /// The followed lines and those above them move with the scroll; the others stay and trail.
    private func scrolled(by delta: Double) {
        guard delta != 0 else { return }
        base += delta
        let limit: Double = Double(viewport)
        for row in positions.indices {
            if row <= focusEnd {
                positions[row] += delta
            }
            positions[row] = base - min(limit, max(-limit, base - positions[row]))
        }
        trailing = true
    }

    /// Each line springs towards 65 % of the offset of the line above it, more softly the further it
    /// is below the followed ones; in steps of at most 1/240 s.
    private func advance(_ frame: Double) {
        let dt: Double = min(frame, 0.05)
        let steps: Int = max(1, Int((dt * 240).rounded(.up)))
        let h: Double = dt / Double(steps)
        let limit: Double = Double(viewport)
        for _ in 0..<steps {
            for row in stride(from: positions.count - 1, through: 0, by: -1) {
                let distance: Double = Double(max(0, row - focusEnd))
                let response: Double = min(1, max(0.35, 1 - 0.25 * distance))
                let stiffness: Double = 100 * response
                let damping: Double = 12 * pow(response, 0.3)
                let neighbour: Double = row > focusEnd && row > 0 ? positions[row - 1] - base : 0
                let goal: Double = base + 0.65 * neighbour
                let acceleration: Double = -stiffness * (positions[row] - goal) - damping * velocities[row]
                velocities[row] += acceleration * h
                positions[row] += velocities[row] * h
                if abs(positions[row] - base) > limit {
                    positions[row] = base + (positions[row] > base ? limit : -limit)
                    velocities[row] = 0
                }
            }
        }
        let resting: Bool = positions.indices.allSatisfy { (row: Int) -> Bool in
            abs(positions[row] - base) <= 0.08 && abs(velocities[row]) <= 0.08
        }
        if resting {
            resetTrail()
        }
    }

    // MARK: Frames

    private func run() {
        guard link == nil else { return }
        let frames: AccompanistFrames = AccompanistFrames { [weak self] (time: CFTimeInterval) in
            self?.frame(at: time)
        }
        let link: CADisplayLink = CADisplayLink(target: frames, selector: #selector(AccompanistFrames.step(_:)))
        // Without a range a display link runs at 60 Hz on ProMotion screens, which a long scroll shows.
        link.preferredFrameRateRange = CAFrameRateRange(minimum: 80, maximum: 120, preferred: 120)
        link.add(to: RunLoop.main, forMode: RunLoop.Mode.common)
        self.link = link
    }

    private func frame(at time: CFTimeInterval) {
        Perf.frame(.scroll)
        let started: CFTimeInterval = Perf.begin()
        defer { Perf.end(.scroll, since: started) }
        let dt: Double = lastFrame == 0 ? 1.0 / 60 : time - lastFrame
        lastFrame = time
        if let leader {
            let next: Double = min(maxPosition, max(0, leader.value(at: time)))
            scrolled(by: next - value)
            value = next
            scroll(CGFloat(next))
            if leader.done(at: time) {
                self.leader = nil
                // The line moved while the list went to it: one more tween, from rest.
                if let target {
                    let rest: Double = destination(of: target)
                    destination = rest
                    if abs(rest - value) >= AccompanistScroller.threshold {
                        self.leader = AccompanistLeader(from: value, to: rest, start: time, duration: duration, velocity: 0)
                    }
                }
            }
        }
        if trailing {
            advance(dt)
            // Each write redraws the list, so only rows on or near the screen move, and only by whole pixels;
            // the rest keep their offset until they come near or the trail rests.
            let pixel: CGFloat = max(1, scrollView?.traitCollection.displayScale ?? 2)
            let low: CGFloat = CGFloat(value) - anchor - viewport / 2
            let high: CGFloat = CGFloat(value) - anchor + viewport * 3 / 2
            var top: CGFloat = 0
            for (row, p) in positions.enumerated() where row < offsets.count && row < heights.count {
                let y: CGFloat = (CGFloat(base - p) * pixel).rounded() / pixel
                let bottom: CGFloat = top + heights[row]
                if bottom + y >= low && top + y <= high && offsets[row].y != y {
                    offsets[row].y = y
                }
                top = bottom + spacing
            }
        }
        place()
        if leader == nil && !trailing {
            stop()
        }
    }
}

// MARK: - List

private struct AccompanistTap {
    let start: Double
    let date: Date
}

/// What the lines are laid out from; the other settings do not move them.
private struct AccompanistLayoutKey: Equatable {
    let lines: [LyricLine]
    let width: CGFloat
    let fontSize: CGFloat
    let lineHeight: CGFloat
    let agents: Bool
    let captionSize: CGFloat

    /// Translations are not laid out but read from the lines as they are drawn, so one arriving or going
    /// opens or closes under its line instead of laying the song out again.
    static func == (lhs: AccompanistLayoutKey, rhs: AccompanistLayoutKey) -> Bool {
        lhs.width == rhs.width && lhs.fontSize == rhs.fontSize && lhs.lineHeight == rhs.lineHeight && lhs.agents == rhs.agents
            && lhs.captionSize == rhs.captionSize && lhs.lines.count == rhs.lines.count
            && zip(lhs.lines, rhs.lines).allSatisfy { sameLayout($0, $1) }
    }

    private static func sameLayout(_ a: LyricLine, _ b: LyricLine) -> Bool {
        a.startSeconds == b.startSeconds && a.endSeconds == b.endSeconds && a.isEnd == b.isEnd && a.text == b.text
            && a.words == b.words && a.romanization == b.romanization && a.furigana == b.furigana
            && a.background.count == b.background.count && zip(a.background, b.background).allSatisfy { sameLayout($0, $1) }
    }
}

private struct AccompanistPlacement: Equatable {
    let revision: Int
    let height: CGFloat
    let focus: CGFloat
    let spacing: CGFloat
    let duration: Double
}

/// The line to follow (-1 for none), the last line that moves with it, and seeks, which ask again.
private struct AccompanistRequest: Equatable {
    let index: Int
    let end: Int
    let seek: Int
}

private struct AccompanistWatch: Equatable {
    let revision: Int
    let playing: Bool
}

/// A romanization or translation as it is measured.
private struct AccompanistCaption: Hashable {
    let text: String
    let size: CGFloat
    let weight: UIFont.Weight
    let width: CGFloat
}

/// Synced lyrics drawn as Android's Accompanist renderer draws them.
struct AccompanistLyricsLines: View {
    let lines: [LyricLine]
    var showsTranslation: Bool = true
    var showsRomanization: Bool = true
    var showsFurigana: Bool = true
    /// The lines' inset, the header's on the stacked layouts.
    var margin: CGFloat = 16
    /// Share lyrics from a held line.
    var onShare: ((LyricLine) -> Void)?

    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(\.nowPlayingShown) private var shown: Bool
    @Environment(\.nowPlayingControlsInset) private var controlsInset: CGFloat
    @Environment(\.nowPlayingControlsShown) private var controlsShown: Bool
    @Environment(\.displayScale) private var displayScale: CGFloat
    @State private var clock: AccompanistClock = AccompanistClock()
    @State private var scroller: AccompanistScroller = AccompanistScroller()
    @State private var position: ScrollPosition = ScrollPosition(edge: .top)
    @State private var items: [AccompanistItem] = []
    @State private var revision: Int = 0
    @State private var size: CGSize = CGSize.zero
    @State private var focus: AccompanistFocus = AccompanistFocus()
    /// True after the user scrolls: the list stops following until it resumes or a line is tapped.
    @State private var manual: Bool = false
    /// A tapped line, followed until playback reaches it or for 1.5 s.
    @State private var clickTarget: Int?
    @State private var tapped: AccompanistTap?
    @State private var seekRevision: Int = 0

    private static let clickTimeout: TimeInterval = 1.5
    /// The last layout: measuring every word again is what made reopening the lyrics slow.
    nonisolated(unsafe) private static var laidOut: (key: AccompanistLayoutKey, items: [AccompanistItem])?
    /// The heights of that layout's romanizations and translations: the list reads them each time it is drawn.
    nonisolated(unsafe) private static var captionHeights: [AccompanistCaption: CGFloat] = [:]

    private var request: AccompanistRequest {
        let end: Int = clickTarget ?? focus.focused.last ?? focus.target
        return AccompanistRequest(index: manual ? -1 : (clickTarget ?? focus.target), end: end, seek: seekRevision)
    }

    var body: some View {
        let style: AccompanistStyle = AccompanistStyle.current
        let background: String = AppSettings.shared.text(TextSetting.playerBackgroundStyle)
        let additive: Bool = style.additive && background != "DEFAULT"
        // The focus is placed in the panel above the controls, whether or not they are shown.
        let anchorY: CGFloat = max(0, size.height - controlsInset) * style.focus
        let visible: CGFloat = controlsShown ? max(0, size.height - controlsInset) : size.height
        let near: Range<Int> = scroller.near(clickTarget ?? focus.target)
        let built: Range<Int> = scroller.built
        let ahead: Range<Int> = scroller.ahead
        let gaps: [CGFloat] = estimates(of: items, style: style)
        ScrollView {
            VStack(alignment: .leading, spacing: style.spacing) {
                ForEach(items) { (item: AccompanistItem) in
                    if built.contains(item.id) || ahead.contains(item.id) {
                        itemView(item, style: style, near: near.contains(item.id))
                            .equatable()
                            .contextMenu {
                                if item.id < lines.count {
                                    LyricsLineMenu(line: lines[item.id], onShare: onShare)
                                }
                            }
                            .onGeometryChange(for: CGFloat.self) { (geometry: GeometryProxy) -> CGFloat in
                                geometry.size.height
                            } action: { (height: CGFloat) in
                                scroller.setHeight(height, of: item.id)
                            }
                            .modifier(AccompanistTrail(scroller: scroller, index: item.id))
                    } else {
                        Color.clear.frame(height: item.id < gaps.count ? gaps[item.id] : 0)
                    }
                }
            }
            // The panel's width whatever the lines' own: they are laid out for it, so an empty stack must not size
            // it, nor may lines laid out for a wider window hold it wide (the list never narrowed with its window,
            // and pushed the player's controls off the window's edge).
            .frame(minWidth: 0, maxWidth: .infinity, alignment: .leading)
            .background {
                AccompanistScrollViewProbe { (view: UIScrollView) in
                    scroller.scrollView = view
                }
            }
            .padding(.horizontal, margin)
            .padding(.top, anchorY)
            .padding(.bottom, size.height + 100)
        }
        .scrollPosition($position)
        .scrollIndicators(.hidden)
        .nowPlayingPanelList()
        .onScrollGeometryChange(for: CGFloat.self) { (geometry: ScrollGeometry) -> CGFloat in
            geometry.contentOffset.y + geometry.contentInsets.top
        } action: { (_: CGFloat, offset: CGFloat) in
            scroller.live = offset
        }
        .onScrollPhaseChange { (_: ScrollPhase, phase: ScrollPhase) in
            if phase == ScrollPhase.interacting {
                scroller.cancel()
                manual = true
                clickTarget = nil
            }
            // Android's auto-resume: once the finger is up and the fling over, after the set delay.
            scroller.resume?.cancel()
            let seconds: Double = AccompanistStyle.current.resumeSeconds
            if manual, phase == ScrollPhase.idle, seconds > 0 {
                scroller.resume = Task { @MainActor in
                    try? await Task.sleep(for: .seconds(seconds))
                    if !Task.isCancelled {
                        manual = false
                    }
                }
            }
        }
        .onChange(of: request) { (_: AccompanistRequest, next: AccompanistRequest) in
            // Hidden in a closed Now Playing: placed at once, without running the display link.
            if shown {
                scroller.follow(index: next.index, end: next.end)
            } else {
                scroller.jump(index: next.index, end: next.end)
            }
        }
        .onChange(of: [showsRomanization, showsTranslation, showsFurigana]) {
            // The reveal spring settles in about 0.7 s.
            scroller.hold(for: 1)
        }
        .onChange(of: gaps) {
            scroller.estimate(gaps)
        }
        .onChange(of: [built, ahead]) {
            scroller.drew([built, ahead])
        }
        .onChange(of: PerfMonitor.shared.off == PerfEffect.lines) {
            scroller.place()
        }
        .onChange(of: lines.map { (line: LyricLine) -> [String?] in [line.translation] + line.background.map { (vocal: LyricLine) -> String? in vocal.translation } }) {
            scroller.hold(for: 1)
        }
        .onChange(of: AccompanistPlacement(revision: revision, height: size.height, focus: style.focus, spacing: style.spacing, duration: style.scrollSeconds)) {
            scroller.configure(viewport: size.height, anchor: anchorY, spacing: style.spacing, duration: style.scrollSeconds)
            scroller.jump(index: request.index, end: request.end)
        }
        .onGeometryChange(for: CGSize.self) { (geometry: GeometryProxy) -> CGSize in
            geometry.size
        } action: { (next: CGSize) in
            size = next
        }
        .mask {
            // Fades in down to just above the focused line, and out over the lower half.
            if size.height > 0 {
                VStack(spacing: 0) {
                    LinearGradient(colors: [Color.clear, Color.black], startPoint: .top, endPoint: .bottom)
                        .frame(height: max(0, anchorY - 16))
                    Color.black
                }
            }
        }
        .mask(alignment: .top) {
            // Fades out over the lower half of what the controls leave uncovered.
            LinearGradient(
                stops: [
                    Gradient.Stop(color: Color.black, location: 0.5),
                    Gradient.Stop(color: Color.clear, location: 1)
                ],
                startPoint: .top,
                endPoint: .bottom
            )
            .frame(height: visible)
            .animation(.smooth(duration: 0.5), value: controlsShown)
        }
        .compositingGroup()
        .blendMode(additive ? BlendMode.plusLighter : BlendMode.normal)
        .overlay(alignment: .bottomTrailing) {
            if manual {
                Button {
                    manual = false
                } label: {
                    Label("resync", systemImage: "arrow.down.to.line")
                        .labelStyle(.iconOnly)
                        .padding(4)
                }
                .buttonStyle(.glass)
                .padding(16)
                .padding(.bottom, size.height - visible)
                .transition(.opacity)
            }
        }
        .animation(.easeInOut(duration: 0.2), value: manual)
        .onAppear {
            scroller.scroll = { [scroller] (y: CGFloat) in
                if let view: UIScrollView = scroller.scrollView {
                    view.setContentOffset(CGPoint(x: view.contentOffset.x, y: y - view.adjustedContentInset.top), animated: false)
                } else {
                    position.scrollTo(y: y)
                }
            }
        }
        .onDisappear {
            scroller.pause()
        }
        .onChange(of: AccompanistLayoutKey(lines: lines, width: size.width - 2 * margin, fontSize: style.fontSize, lineHeight: style.lineHeight, agents: style.agents, captionSize: (20 * style.romanizationScale).rounded()), initial: true) { (_: AccompanistLayoutKey, key: AccompanistLayoutKey) in
            guard key.width > 0 else { return }
            if let laidOut = AccompanistLyricsLines.laidOut, laidOut.key == key {
                items = laidOut.items
            } else {
                items = Perf.measure(.layout) {
                    AccompanistLayout.items(lines: key.lines, width: key.width, fontSize: key.fontSize, lineHeight: key.lineHeight, agents: key.agents, captionSize: key.captionSize)
                }
                AccompanistLyricsLines.laidOut = (key: key, items: items)
                AccompanistLyricsLines.captionHeights = [:]
            }
            scroller.reset(heights: estimates(of: items, style: style))
            focus = AccompanistFocus(items: items, time: clock.ms(at: Date.now), origin: player.songStart * 1000)
            revision += 1
        }
        .task(id: shown) {
            guard shown else { return }
            var discontinuities: Int32 = IosPlayer.shared.discontinuities
            var track: String? = nil
            for await state in IosPlayer.shared.state {
                // Bumped before the state that carries the seek or the new track.
                let marker: Int32 = IosPlayer.shared.discontinuities
                let id: String? = state.current?.id
                clock.report(seconds: state.positionSeconds, running: state.isPlaying && !state.isLoading, jump: marker != discontinuities || id != track)
                discontinuities = marker
                track = id
                tick()
            }
        }
        .onChange(of: NowPlayingSession.shared.scrubSeconds) {
            tick()
        }
        .task(id: AccompanistWatch(revision: revision, playing: player.isPlaying && shown)) {
            // While paused the focus only moves when the player reports, which ticks above.
            tick()
            while player.isPlaying && shown && !Task.isCancelled {
                let time: Double = clock.ms(at: Date.now)
                let boundary: Double = AccompanistFocus.nextBoundary(of: items, after: time)
                // At 2x a boundary 1 s of song away comes in half a second.
                let speed: Double = max(0.1, Double(player.speed))
                try? await Task.sleep(for: .seconds(min(0.25, max(0.004, (boundary - time) / 1000 / speed))))
                tick()
            }
        }
        .task(id: clickTarget) {
            guard clickTarget != nil else { return }
            try? await Task.sleep(for: .seconds(AccompanistLyricsLines.clickTimeout))
            if !Task.isCancelled {
                clickTarget = nil
            }
        }
    }

    /// What each line is as tall as at rest, without its vocals, which only the sung line shows: the lines that
    /// are not built are gaps of these heights, as Android's are of its estimatedHeightPx.
    private func estimates(of items: [AccompanistItem], style: AccompanistStyle) -> [CGFloat] {
        items.map { (item: AccompanistItem) -> CGFloat in
            let romanization: String? = showsRomanization && !item.text.captioned ? item.romanization : nil
            let translation: String? = showsTranslation && item.id < lines.count ? lines[item.id].translation : nil
            let text: CGFloat = item.text.height(captions: showsRomanization, furigana: showsFurigana)
            let gap: CGFloat = romanization != nil || translation != nil ? 8 : 0
            let romanized: CGFloat = height(of: romanization, size: 20 * style.romanizationScale, weight: UIFont.Weight.semibold, width: item.text.layoutWidth)
            let translated: CGFloat = height(of: translation, size: 18 * style.translationScale, weight: UIFont.Weight.bold, width: item.text.layoutWidth)
            return text + gap + romanized + translated
        }
    }

    /// A caption's height as the line draws it, wrapped at `width`.
    private func height(of caption: String?, size: CGFloat, weight: UIFont.Weight, width: CGFloat) -> CGFloat {
        guard let caption else { return 0 }
        let key: AccompanistCaption = AccompanistCaption(text: caption, size: size, weight: weight, width: width)
        if let height: CGFloat = AccompanistLyricsLines.captionHeights[key] {
            return height
        }
        // ponytail: measured as UIKit wraps it, which SwiftUI's text is taken to match; where it does not, the line
        // corrects the list once it is built. Keep each line's measured height if that ever shows.
        let box: CGRect = (caption as NSString).boundingRect(
            with: CGSize(width: width, height: CGFloat.greatestFiniteMagnitude),
            options: [NSStringDrawingOptions.usesLineFragmentOrigin, NSStringDrawingOptions.usesFontLeading],
            attributes: [NSAttributedString.Key.font: UIFont.systemFont(ofSize: size, weight: weight)],
            context: nil
        )
        // To a pixel, as SwiftUI sizes a text.
        let height: CGFloat = (box.height * displayScale).rounded(.up) / displayScale
        AccompanistLyricsLines.captionHeights[key] = height
        return height
    }

    private func itemView(_ item: AccompanistItem, style: AccompanistStyle, near: Bool) -> AccompanistItemView {
        let first: Int = focus.focused.first ?? focus.target
        let last: Int = focus.focused.last ?? focus.target
        let focused: Bool = focus.focused.contains(item.id)
        let dots: AccompanistBreak? = focus.dots?.item == item.id ? focus.dots : nil
        return AccompanistItemView(
            item: item,
            layout: revision,
            focused: focused,
            sung: item.id < first,
            distance: max(0, first - item.id, item.id - last),
            dots: dots,
            near: near,
            running: (focused || dots != nil) && player.isPlaying && shown,
            manual: manual,
            revision: focused ? seekRevision : 0,
            style: style,
            showsRomanization: showsRomanization,
            showsTranslation: showsTranslation,
            showsFurigana: showsFurigana,
            translation: item.id < lines.count ? lines[item.id].translation : nil,
            vocalTranslations: item.id < lines.count ? lines[item.id].background.map { (vocal: LyricLine) -> String? in vocal.translation } : [],
            // Android's primary over the plain background, white over the cover's colours.
            ink: AppSettings.shared.text(TextSetting.playerBackgroundStyle) == "DEFAULT" ? Theme.accent : Color.white,
            clock: clock
        ) {
            tap(item)
        }
    }

    /// Moves the focus and notices seeks; runs on each player report and at the focus's boundaries.
    private func tick() {
        let step: (time: Double, seek: Bool) = clock.step()
        if step.seek {
            seeked(to: step.time)
        }
        let next: AccompanistFocus = AccompanistFocus(items: items, time: step.time, origin: player.songStart * 1000)
        if next != focus {
            focus = next
        }
        if let clicked = clickTarget, focus.target == clicked {
            clickTarget = nil
        }
    }

    /// The seek a tapped line asked for is already being followed.
    private func seeked(to time: Double) {
        if let tapped, Date.now.timeIntervalSince(tapped.date) < AccompanistLyricsLines.clickTimeout, abs(time - tapped.start) <= 600 {
            return
        }
        seekRevision += 1
    }

    private func tap(_ item: AccompanistItem) {
        manual = false
        clickTarget = item.id
        tapped = AccompanistTap(start: item.lineStart, date: Date.now)
        guard AppSettings.shared.isOn(BoolSetting.lyricsClick) else { return }
        player.seek(to: item.lineStart / 1000)
    }
}

/// Draws a line where its spring has it while the lines trail; only this reads the springs each frame.
private struct AccompanistTrail: ViewModifier {
    let scroller: AccompanistScroller
    let index: Int

    func body(content: Content) -> some View {
        content.offset(y: scroller.offset(of: index))
    }
}

// MARK: - Line

private struct AccompanistItemView: View, Equatable {
    let item: AccompanistItem
    /// The layout `item` comes from.
    let layout: Int
    let focused: Bool
    let sung: Bool
    let distance: Int
    let dots: AccompanistBreak?
    /// Within a quarter of the view's height of the screen: only these lines blur, and move as their captions open or close.
    let near: Bool
    let running: Bool
    let manual: Bool
    /// Redraws a paused line after a seek.
    let revision: Int
    let style: AccompanistStyle
    let showsRomanization: Bool
    let showsTranslation: Bool
    let showsFurigana: Bool
    /// The line's translation and its background vocals' as they are now, not as laid out.
    let translation: String?
    let vocalTranslations: [String?]
    let ink: Color
    let clock: AccompanistClock
    let onTap: () -> Void

    @Environment(\.displayScale) private var displayScale: CGFloat
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency: Bool
    @Environment(\.colorSchemeContrast) private var contrast: ColorSchemeContrast
    /// Counts the sung line's boundaries, where its vocals come and go: each draws it again.
    @State private var beat: Int = 0

    private static let maxBlur: CGFloat = 12
    private static let reveal: Animation = Animation.interpolatingSpring(mass: 1, stiffness: 180, damping: 26.83)

    nonisolated static func == (lhs: AccompanistItemView, rhs: AccompanistItemView) -> Bool {
        lhs.layout == rhs.layout && lhs.item.id == rhs.item.id && lhs.focused == rhs.focused && lhs.sung == rhs.sung
            && lhs.distance == rhs.distance && lhs.dots == rhs.dots && lhs.near == rhs.near && lhs.running == rhs.running
            && lhs.manual == rhs.manual && lhs.revision == rhs.revision && lhs.style == rhs.style
            && lhs.showsRomanization == rhs.showsRomanization && lhs.showsTranslation == rhs.showsTranslation && lhs.ink == rhs.ink
            && lhs.showsFurigana == rhs.showsFurigana && lhs.translation == rhs.translation && lhs.vocalTranslations == rhs.vocalTranslations
    }

    var body: some View {
        let _ = Perf.tick(.rows)
        let sharp: Bool = PerfMonitor.shared.off == PerfEffect.blur
        let split: Bool = PerfMonitor.shared.off == PerfEffect.group
        // A line without word times has nothing that moves between focus changes.
        let live: Bool = focused && running && item.text.animated
        let pulse: [Int] = live ? [layout, revision, beat] : []
        VStack(alignment: .leading, spacing: 0) {
            if let dots {
                AccompanistDots(
                    start: dots.start,
                    end: dots.end,
                    rightAligned: item.rightAligned,
                    height: style.fontSize * style.lineHeight,
                    spacing: style.spacing,
                    running: running,
                    ink: ink,
                    clock: clock
                )
            }
            Button(action: onTap) {
                // The sung words move on Core Animation's clock: the line itself only changes as its background vocals come and go.
                // The clock is read here, when the line is drawn again, and not in a timeline around the line:
                // a sweep's window draws with the timeline, to compare what each costs SwiftUI on every frame.
                if PerfMonitor.shared.off == PerfEffect.timeline {
                    TimelineView(AccompanistLineSchedule(paused: !live, clock: clock, boundaries: boundaries)) { context in
                        line(at: clock.ms(at: context.date))
                    }
                } else {
                    line(at: clock.ms(at: Date.now))
                }
            }
            .buttonStyle(AccompanistPress())
            .animation(Animation.interpolatingSpring(mass: 1, stiffness: 1500, damping: 77.46)) { content in
                content.opacity(focused ? 1 : (sung ? style.sungOpacity : 0.4))
            }
            .animation(focused ? Animation.timingCurve(0, 0, 0.2, 1, duration: 0.6) : Animation.timingCurve(0.42, 0, 0.58, 1, duration: 0.3)) { content in
                content.scaleEffect(focused ? 1 : 0.98, anchor: item.rightAligned ? UnitPoint.bottomTrailing : UnitPoint.bottomLeading)
            }
            .animation(Animation.timingCurve(0.4, 0, 0.2, 1, duration: manual ? 0.1 : 0.3)) { content in
                let radius: CGFloat = manual || !near || reduceTransparency || contrast == ColorSchemeContrast.increased || sharp ? 0 : blurRadius
                // One blurred layer a line, as Android's. Ungrouped, every text of the line is blurred on its own:
                // a dozen layers a line with furigana or captions, each blurred again by the render server on
                // every frame, which it then cannot draw in time.
                if split {
                    content.blur(radius: radius)
                } else {
                    content.compositingGroup().blur(radius: radius)
                }
            }
        }
        .task(id: pulse) {
            guard live else { return }
            // As the timeline was: at the line's next boundary, and at least twice a second. A boundary it
            // wakes just short of stays the next one.
            let at: Double = clock.ms(at: Date.now)
            let boundary: Double = boundaries.filter { (boundary: Double) -> Bool in boundary > at }.min() ?? Double.infinity
            try? await Task.sleep(for: .seconds(min(0.5, max(1.0 / 120, (boundary - at) / 1000))))
            if !Task.isCancelled {
                beat &+= 1
            }
        }
    }

    private var boundaries: [Double] {
        (item.before + item.after).flatMap { (vocal: AccompanistVocal) -> [Double] in [vocal.visibleFrom, vocal.visibleUntil] }
    }

    /// Android's radius is in pixels and drawn in steps of two.
    private var blurRadius: CGFloat {
        let pixels: CGFloat = style.blur ? min(CGFloat(distance) * style.blurStrength, AccompanistItemView.maxBlur) : 0
        let stepped: CGFloat = pixels < 0.5 ? 0 : max(1, (pixels / 2).rounded()) * 2
        return stepped / displayScale
    }

    private func line(at live: Double) -> some View {
        // A line that is not sung is either over or still to come, as a whole.
        let time: Double = focused ? live : (live >= item.end ? Double.infinity : -Double.infinity)
        let shown: [Bool] = (item.before + item.after).map { (vocal: AccompanistVocal) -> Bool in
            vocal.visibleFrom <= time && time < vocal.visibleUntil
        }
        // Only the lines by where the list rests open and close: one it is passing or leaving takes its new height
        // at once, and the list holds its place. After the user scrolled it rests on no line, so there they all move.
        let spring: Animation? = near || manual ? AccompanistItemView.reveal : nil
        return VStack(alignment: .leading, spacing: 0) {
            ForEach(item.before.indices, id: \.self) { (index: Int) in
                vocal(item.before[index], time: time)
            }
            AccompanistTextView(text: item.text, time: time, scale: displayScale, captions: showsRomanization ? 1 : 0, furigana: showsFurigana ? 1 : 0, ink: ink, clock: clock, running: running)
            captions(romanization: item.text.captioned ? nil : item.romanization, translation: translation, text: item.text, rightAligned: item.rightAligned)
            ForEach(item.after.indices, id: \.self) { (index: Int) in
                vocal(item.after[index], time: time)
            }
        }
        .animation(spring, value: shown)
        .animation(spring, value: showsRomanization)
        .animation(spring, value: showsTranslation)
        .animation(spring, value: showsFurigana)
        .animation(spring, value: translation)
        .animation(spring, value: vocalTranslations)
    }

    /// Android's captions under a line: its romanization at 18 pt semibold, its translation at 18 pt bold
    /// and 60 %, 8 pt below it; turning one on or off opens or closes it on the reveal spring.
    @ViewBuilder
    private func captions(romanization: String?, translation: String?, text: AccompanistText, rightAligned: Bool) -> some View {
        let romanized: Bool = showsRomanization && romanization != nil
        let translated: Bool = showsTranslation && translation != nil
        let arriving: AnyTransition = .modifier(active: AccompanistRevealing(progress: 0), identity: AccompanistRevealing(progress: 1))
        // Kept laid out, as Android keeps them: each opens its height on the reveal spring, scaled and faded
        // about its centre, so the line grows smoothly instead of jumping; so does a translation arriving.
        // As Android's: wrapped at the line's own width and set to its side, the side its rows are on.
        VStack(alignment: rightAligned ? HorizontalAlignment.trailing : HorizontalAlignment.leading, spacing: 0) {
            if let romanization {
                caption(romanization, size: 20 * style.romanizationScale, weight: Font.Weight.semibold, opacity: 1, text: text, rightAligned: rightAligned)
                    .modifier(AccompanistRevealing(progress: romanized ? 1 : 0))
                    .transition(arriving)
            }
            if let translation {
                caption(translation, size: 18 * style.translationScale, weight: Font.Weight.bold, opacity: 0.6, text: text, rightAligned: rightAligned)
                    .modifier(AccompanistRevealing(progress: translated ? 1 : 0))
                    .transition(arriving)
            }
        }
        .padding(.top, romanized || translated ? 8 : 0)
    }

    private func caption(_ caption: String, size: CGFloat, weight: Font.Weight, opacity: Double, text: AccompanistText, rightAligned: Bool) -> some View {
        Text(verbatim: caption)
            .font(.system(size: size, weight: weight))
            .foregroundStyle(ink.opacity(opacity))
            .multilineTextAlignment(rightAligned ? TextAlignment.trailing : TextAlignment.leading)
            .frame(maxWidth: text.layoutWidth, alignment: rightAligned ? Alignment.trailing : Alignment.leading)
            .fixedSize(horizontal: false, vertical: true)
            .frame(width: text.width, alignment: rightAligned ? Alignment.trailing : Alignment.leading)
    }

    /// Kept laid out, as the captions are: its height opens and closes on the reveal spring, so the lines
    /// below move with it, where a view coming or going would leave them to jump.
    private func vocal(_ vocal: AccompanistVocal, time: Double) -> some View {
        let shown: Bool = vocal.visibleFrom <= time && time < vocal.visibleUntil
        let anchor: UnitPoint = UnitPoint(x: vocal.rightAligned ? 1 : 0, y: vocal.fromBottom ? 1 : 0)
        return VStack(alignment: vocal.rightAligned ? HorizontalAlignment.trailing : HorizontalAlignment.leading, spacing: 0) {
            AccompanistTextView(text: vocal.text, time: time, scale: displayScale, captions: showsRomanization ? 1 : 0, furigana: showsFurigana ? 1 : 0, ink: ink, clock: clock, running: running)
            captions(romanization: vocal.text.captioned ? nil : vocal.romanization, translation: vocal.source < vocalTranslations.count ? vocalTranslations[vocal.source] : nil, text: vocal.text, rightAligned: vocal.rightAligned)
        }
        .padding(.vertical, 8)
        .opacity(0.6)
        // Android's LyricsReveal from the corner it grows out of.
        .modifier(AccompanistRevealing(progress: shown ? 1 : 0, anchor: anchor))
    }
}

/// How background vocals open: from 80 % size, fading in over the first 65 % and sharpening from an
/// 8 pt blur, all on the one spring's progress.
private struct AccompanistReveal: ViewModifier, Animatable {
    var progress: CGFloat
    let anchor: UnitPoint

    var animatableData: CGFloat {
        get { progress }
        set { progress = newValue }
    }

    func body(content: Content) -> some View {
        content
            .scaleEffect(0.8 + 0.2 * progress, anchor: anchor)
            .opacity(min(1, max(0, progress / 0.65)))
            // None once hidden: a blur is drawn offscreen even when nothing shows.
            .blur(radius: progress <= 0 ? 0 : 8 * max(0, 1 - progress))
    }
}

/// Android's LyricsReveal: the height opens with the progress, the content centred in it, scaled, faded and sharpened.
private struct AccompanistRevealing: ViewModifier, Animatable {
    var progress: CGFloat
    /// Where it scales from; its y is also where the content sits in the opening height.
    var anchor: UnitPoint = .center

    var animatableData: CGFloat {
        get { progress }
        set { progress = newValue }
    }

    func body(content: Content) -> some View {
        AccompanistRevealHeight(progress: progress, pivot: anchor.y) {
            content.modifier(AccompanistReveal(progress: progress, anchor: anchor))
        }
    }
}

/// The content's own height times the progress; `pivot` 0 keeps its top in place, 1 its bottom.
private struct AccompanistRevealHeight: Layout {
    var progress: CGFloat
    var pivot: CGFloat = 0.5

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard let content: LayoutSubview = subviews.first else { return CGSize.zero }
        let size: CGSize = content.sizeThatFits(proposal)
        return CGSize(width: size.width, height: size.height * min(1, max(0, progress)))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        guard let content: LayoutSubview = subviews.first else { return }
        let size: CGSize = content.sizeThatFits(proposal)
        content.place(at: CGPoint(x: bounds.minX, y: bounds.minY + (bounds.height - size.height) * pivot), proposal: ProposedViewSize(size))
    }
}

/// A rounded highlight while a line is pressed, reaching 8 pt above and below it.
private struct AccompanistPress: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .contentShape(Rectangle().inset(by: -8))
            .background {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(Color.white.opacity(configuration.isPressed ? 0.12 : 0))
                    .padding(.vertical, -8)
            }
    }
}

/// The rows of a line, word-synced ones filling as they are sung.
private struct AccompanistTextView: View, Animatable {
    let text: AccompanistText
    /// Playback time in ms: infinite for a line that is over, minus infinite for one still to come.
    let time: Double
    let scale: CGFloat
    /// How far the word captions are shown, 0 to 1: their band under each row opens with it, as Android's
    /// BandCaption does on the reveal spring.
    var captions: CGFloat
    /// The same for the furigana over the rows.
    var furigana: CGFloat
    let ink: Color
    let clock: AccompanistClock
    let running: Bool

    var animatableData: AnimatablePair<CGFloat, CGFloat> {
        get { AnimatablePair(captions, furigana) }
        set {
            captions = newValue.first
            furigana = newValue.second
        }
    }

    /// Room around a row for its rising, swelling and glowing words, which its fill mask must not cut.
    static let margin: CGFloat = 24

    var body: some View {
        let _ = Perf.tick(.text)
        let rows: [AccompanistRow] = text.rows(at: min(1, max(0, captions)))
        // While a toggle animates, the rows are drawn here frame by frame, so the fill reads the clock itself.
        let time: Double = self.time.isFinite && !settled ? clock.ms(at: Date.now) : self.time
        VStack(alignment: .leading, spacing: 0) {
            ForEach(rows.indices, id: \.self) { (index: Int) in
                band(rows[index], time: time)
                    // Android's wrappedRowSpacing: 8 more under a captioned row that another row follows.
                    .padding(.bottom, rows[index].captioned && index < rows.count - 1 ? 8 * min(1, max(0, captions)) : 0)
            }
        }
        .frame(width: text.width, alignment: .leading)
    }

    private var settled: Bool {
        (captions == 0 || captions == 1) && (furigana == 0 || furigana == 1)
    }

    @ViewBuilder
    private func band(_ row: AccompanistRow, time: Double) -> some View {
        if row.reveal < 1 {
            self.row(row, time: time)
                .padding(.leading, row.x)
                .modifier(AccompanistRevealing(progress: row.reveal, anchor: .top))
        } else {
            self.row(row, time: time)
                .padding(.leading, row.x)
        }
    }

    @ViewBuilder
    private func row(_ row: AccompanistRow, time: Double) -> some View {
        // Furigana and captions sit on their units, so such a row is drawn unit by unit even at rest.
        if time.isFinite && text.animated && settled && PerfMonitor.shared.off != PerfEffect.platform {
            let top: CGFloat = row.ruby ? text.rubyHeight * furigana : 0
            let height: CGFloat = top + text.rowHeight + (row.captioned ? text.captionHeight * captions : 0)
            AccompanistLayerRow(row: row, text: text, time: time, top: top, height: height, captions: captions == 1, furigana: furigana == 1, ink: ink, scale: scale, clock: clock, running: running)
                .frame(width: row.width, height: height)
                .allowsHitTesting(false)
                .accessibilityRepresentation {
                    Text(verbatim: row.text)
                }
        } else if time.isFinite || row.ruby || row.captioned {
            liveRow(row, time: time)
        } else {
            // Over or still to come: every word is at rest, so the row is one text, 4 px low and dim until sung.
            let waiting: Bool = text.animated && time < 0
            Text(verbatim: row.text)
                .font(text.font)
                .foregroundStyle(ink)
                .fixedSize()
                .frame(width: row.width, height: text.rowHeight, alignment: .leading)
                .offset(y: waiting ? 4 / scale : 0)
                .opacity(waiting ? 0.2 : 1)
        }
    }

    @ViewBuilder
    private func liveRow(_ row: AccompanistRow, time: Double) -> some View {
        let top: CGFloat = row.ruby ? text.rubyHeight * min(1, max(0, furigana)) : 0
        let height: CGFloat = top + text.rowHeight + (row.captioned ? text.captionHeight * min(1, max(0, captions)) : 0)
        let words = ZStack(alignment: .topLeading) {
            ForEach(row.units.indices, id: \.self) { (index: Int) in
                unit(row.units[index], top: top, height: height, time: time)
            }
        }
        .frame(width: row.width, height: height, alignment: .topLeading)
        if !text.animated || time >= row.sweepEnd {
            words
        } else if time < row.start {
            words.opacity(0.2)
        } else {
            words
                .padding(AccompanistTextView.margin)
                .mask {
                    // The captions under the words fill on their own track, timed as their words.
                    VStack(spacing: 0) {
                        sweep(row, centre: AccompanistLayout.sweepCentre(of: row, at: time, fade: text.fade, rtl: text.rtl))
                            .frame(height: row.captioned ? AccompanistTextView.margin + top + text.rowHeight : nil)
                        if row.captioned {
                            sweep(row, centre: AccompanistLayout.captionSweepCentre(of: row, at: time, fade: text.fade, rtl: text.rtl))
                        }
                    }
                }
                .padding(-AccompanistTextView.margin)
        }
    }

    /// Lit up to the fill's centre, unlit (0.2) past it, with a soft edge one "M" wide.
    private func sweep(_ row: AccompanistRow, centre: CGFloat) -> LinearGradient {
        let total: CGFloat = max(1, row.width + 2 * AccompanistTextView.margin)
        let from: CGFloat = (centre - text.fade / 2 + AccompanistTextView.margin) / total
        let to: CGFloat = (centre + text.fade / 2 + AccompanistTextView.margin) / total
        let lit: Color = Color.white
        let unlit: Color = Color.white.opacity(0.2)
        return LinearGradient(
            colors: text.rtl ? [unlit, lit] : [lit, unlit],
            startPoint: UnitPoint(x: from, y: 0.5),
            endPoint: UnitPoint(x: to, y: 0.5)
        )
    }

    private func unit(_ unit: AccompanistUnit, top: CGFloat, height: CGFloat, time: Double) -> some View {
        // Words start 4 px low and rise over 700 ms.
        let rise: CGFloat = CGFloat(progress(from: unit.rise, over: 700, at: time))
        let lift: CGFloat = text.animated ? 4 * (1 - rise) * (1 - rise) / scale : 0
        let swell: CGFloat = CGFloat(progress(from: unit.effectStart, over: unit.effectDuration, at: time))
        let glowProgress: CGFloat = unit.glowStart.map { (start: Double) -> CGFloat in CGFloat(progress(from: start, over: unit.effectDuration, at: time)) } ?? swell
        // Rises to full by 30 % of the word and fades from 70 %, in 64 steps.
        let glow: CGFloat = unit.glow ? (min(1, glowProgress * (1 - glowProgress) / 0.21) * 64).rounded(.down) / 64 : 0
        // Furigana over the kanji and the caption under the word move with it.
        return ZStack(alignment: .topLeading) {
            ForEach(unit.rubies.indices, id: \.self) { (index: Int) in
                let ruby: AccompanistRuby = unit.rubies[index]
                Text(verbatim: ruby.text)
                    .font(text.rubyFont)
                    .foregroundStyle(ink)
                    .fixedSize()
                    .modifier(AccompanistReveal(progress: furigana, anchor: .center))
                    // Centred in its band while the band opens.
                    .offset(x: ruby.x + (ruby.base - ruby.width) / 2, y: top - text.rubyHeight + (1 - min(1, max(0, furigana))) * text.rubyHeight / 2)
            }
            Group {
                if let shaped = unit.shaped {
                    Text(verbatim: shaped)
                        .font(text.font)
                        .foregroundStyle(ink)
                        .fixedSize()
                        .offset(x: unit.shapedOffset)
                        .frame(width: unit.width, height: text.rowHeight, alignment: .leading)
                        .clipped()
                } else {
                    Text(verbatim: unit.text)
                        .font(text.font)
                        .foregroundStyle(ink)
                        .fixedSize()
                        .frame(width: unit.width, height: text.rowHeight, alignment: .leading)
                }
            }
            .offset(y: top)
            if let caption = unit.caption {
                Text(verbatim: caption)
                    .font(text.captionFont)
                    .foregroundStyle(ink)
                    .fixedSize()
                    .modifier(AccompanistReveal(progress: captions, anchor: .center))
                    // Centred in its band while the band opens, as Android places it.
                    .offset(x: unit.captionX, y: top + text.rowHeight + 4 - (1 - min(1, max(0, captions))) * text.captionHeight / 2)
            }
        }
        .frame(width: unit.width, height: height, alignment: .topLeading)
        .modifier(AccompanistGlow(color: ink, glow: glow, scale: scale))
        .scaleEffect(1 + 4 * unit.swell * swell * (1 - swell), anchor: UnitPoint(x: unit.pivot / max(1, unit.width), y: (top + text.rowHeight) / max(1, height)))
        // A word changing row as the captions open or close: the reveal's scale and fade.
        .scaleEffect(unit.blend < 1 ? 0.8 + 0.2 * unit.blend : 1)
        .opacity(unit.blend < 1 ? Double(min(1, max(0, unit.blend / 0.65))) : 1)
        .offset(x: unit.x)
        // A render transform, not a layout offset, which would snap the 4 px rise to whole pixels.
        .transformEffect(CGAffineTransform(translationX: 0, y: lift))
    }

    private func progress(from start: Double, over duration: Double, at time: Double) -> Double {
        min(1, max(0, (time - start) / max(1, duration)))
    }
}

/// A word's glow. Most words are at rest, so they skip the shadow pass entirely.
private struct AccompanistGlow: ViewModifier {
    let color: Color
    let glow: CGFloat
    let scale: CGFloat

    func body(content: Content) -> some View {
        if glow > 0 {
            content.shadow(color: color.opacity(0.4 * glow), radius: 10 * glow / scale)
        } else {
            content
        }
    }
}

/// Updates the sung line when one of its background vocals comes or goes, and twice a second so its
/// layers' clock keeps to the player's, through rate changes and seeks that move no line.
private struct AccompanistLineSchedule: TimelineSchedule {
    let paused: Bool
    let clock: AccompanistClock
    /// Playback times in ms.
    let boundaries: [Double]

    func entries(from startDate: Date, mode: TimelineScheduleMode) -> Entries {
        Entries(schedule: self, start: startDate, origin: MainActor.assumeIsolated { clock.ms(at: startDate) }, date: nil)
    }

    struct Entries: Sequence, IteratorProtocol {
        let schedule: AccompanistLineSchedule
        let start: Date
        let origin: Double
        var date: Date?

        mutating func next() -> Date? {
            guard let date else {
                self.date = start
                return start
            }
            guard !schedule.paused else { return nil }
            let at: Double = origin + date.timeIntervalSince(start) * 1000
            let boundary: Double = schedule.boundaries.filter { (boundary: Double) -> Bool in boundary > at + 1 }.min() ?? Double.infinity
            let next: Date = date.addingTimeInterval(Swift.min(0.5, Swift.max(1.0 / 120, (boundary - at) / 1000)))
            self.date = next
            return next
        }
    }
}

/// A sung row on Core Animation: its words' rise, swell and glow and its fill are layer animations on a
/// clock that runs with playback, so the render server draws them without the main thread.
private struct AccompanistLayerRow: UIViewRepresentable {
    let row: AccompanistRow
    let text: AccompanistText
    /// Changes with every update, each of which sets the layers' clock to the player's again.
    let time: Double
    let top: CGFloat
    let height: CGFloat
    let captions: Bool
    let furigana: Bool
    let ink: Color
    let scale: CGFloat
    let clock: AccompanistClock
    let running: Bool

    func makeUIView(context: Context) -> AccompanistLayerView {
        AccompanistLayerView()
    }

    func updateUIView(_ uiView: AccompanistLayerView, context: Context) {
        uiView.show(self)
    }
}

private final class AccompanistLayerView: UIView {
    /// Its time is the playback position in seconds, plus one, as an animation can't begin at 0.
    private let clockLayer: CALayer = CALayer()
    private let words: CALayer = CALayer()
    private var key: Int?
    private var line: AccompanistLayerRow?

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        layer.addSublayer(clockLayer)
        clockLayer.addSublayer(words)
        NotificationCenter.default.addObserver(self, selector: #selector(restore), name: UIApplication.willEnterForegroundNotification, object: nil)
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window != nil {
            restore()
        }
    }

    /// The system drops a layer's animations when the app leaves the screen or the view its window.
    @objc private func restore() {
        key = nil
        if let line {
            show(line)
        }
    }

    func show(_ line: AccompanistLayerRow) {
        self.line = line
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        let key: Int = AccompanistLayerView.key(line)
        let built: Bool = key != self.key
        if built {
            self.key = key
            build(line)
        }
        // Set again only when it has drifted, so the fill never steps.
        let speed: Float = line.running ? max(0.1, IosPlayerController.shared.speed) : 0
        let target: CFTimeInterval = AccompanistLayerView.seconds(line.clock.ms(at: Date.now))
        if built || clockLayer.speed != speed || abs(clockLayer.convertTime(CACurrentMediaTime(), from: nil) - target) > 0.05 {
            clockLayer.speed = speed
            clockLayer.timeOffset = target
            clockLayer.beginTime = layer.convertTime(CACurrentMediaTime(), from: nil)
        }
        CATransaction.commit()
    }

    private static func seconds(_ ms: Double) -> CFTimeInterval {
        ms / 1000 + 1
    }

    private static func key(_ line: AccompanistLayerRow) -> Int {
        var hasher: Hasher = Hasher()
        for unit in line.row.units {
            hasher.combine(unit.text)
            hasher.combine(unit.start)
            hasher.combine(unit.end)
            hasher.combine(unit.x)
            hasher.combine(unit.width)
            hasher.combine(unit.caption)
            hasher.combine(unit.rubies.count)
        }
        hasher.combine(line.row.width)
        hasher.combine(line.top)
        hasher.combine(line.height)
        hasher.combine(line.captions)
        hasher.combine(line.furigana)
        hasher.combine(line.scale)
        hasher.combine(line.text.fontSize)
        hasher.combine(line.ink)
        // A sweep's window without the glow or the fill builds the row again.
        hasher.combine(PerfMonitor.shared.off)
        return hasher.finalize()
    }

    private func build(_ line: AccompanistLayerRow) {
        let row: AccompanistRow = line.row
        let text: AccompanistText = line.text
        let ink: UIColor = UIColor(line.ink).resolvedColor(with: traitCollection)
        clockLayer.frame = CGRect(x: 0, y: 0, width: row.width, height: line.height)
        words.frame = clockLayer.bounds
        words.sublayers?.forEach { (sublayer: CALayer) in sublayer.removeFromSuperlayer() }
        for unit in row.units {
            // As the SwiftUI unit: the glow and swell on the word, its 4 px rise over them.
            let rise: CALayer = CALayer()
            rise.frame = CGRect(x: unit.x, y: 0, width: unit.width, height: line.height)
            let body: CALayer = CALayer()
            body.anchorPoint = CGPoint(x: unit.pivot / max(1, unit.width), y: (line.top + text.rowHeight) / max(1, line.height))
            body.frame = rise.bounds
            // Drawn finer for a swelling word, which would otherwise blur at its peak.
            let detail: CGFloat = line.scale * (1 + max(0, unit.swell))
            if let shaped = unit.shaped {
                body.addSublayer(AccompanistLayerView.label(shaped, font: text.uiFont, ink: ink, scale: detail, x: unit.shapedOffset, y: line.top, band: text.rowHeight, clip: unit.width))
            } else {
                body.addSublayer(AccompanistLayerView.label(unit.text, font: text.uiFont, ink: ink, scale: detail, x: 0, y: line.top, band: text.rowHeight, clip: nil))
            }
            if line.furigana {
                for ruby in unit.rubies {
                    body.addSublayer(AccompanistLayerView.label(ruby.text, font: text.rubyUIFont, ink: ink, scale: detail, x: ruby.x + (ruby.base - ruby.width) / 2, y: line.top - text.rubyHeight, band: nil, clip: nil))
                }
            }
            if line.captions, let caption = unit.caption {
                body.addSublayer(AccompanistLayerView.label(caption, font: text.captionUIFont, ink: ink, scale: detail, x: unit.captionX, y: line.top + text.rowHeight + 4, band: nil, clip: nil))
            }
            if unit.glow && PerfMonitor.shared.off != PerfEffect.glow {
                // Rises to full by 30 % of the word and fades from 70 %.
                let ramp: [Double] = (0...8).map { (step: Int) -> Double in 0.3 * Double(step) / 8 }
                let times: [Double] = ramp + ramp.reversed().map { (p: Double) -> Double in 1 - p }
                let glow: [Double] = times.map { (p: Double) -> Double in min(1, p * (1 - p) / 0.21) }
                let start: Double = unit.glowStart ?? unit.effectStart
                body.shadowColor = ink.cgColor
                body.shadowOffset = CGSize.zero
                body.shadowOpacity = 0
                body.add(AccompanistLayerView.keyframes("shadowOpacity", start: start, duration: unit.effectDuration, times: times, values: glow.map { (value: Double) -> Double in 0.4 * value }), forKey: "glow")
                body.add(AccompanistLayerView.keyframes("shadowRadius", start: start, duration: unit.effectDuration, times: times, values: glow.map { (value: Double) -> Double in 10 * value / Double(line.scale) }), forKey: "glowRadius")
            }
            if unit.swell > 0 {
                let times: [Double] = (0...16).map { (step: Int) -> Double in Double(step) / 16 }
                let values: [Double] = times.map { (p: Double) -> Double in 1 + 4 * Double(unit.swell) * p * (1 - p) }
                body.add(AccompanistLayerView.keyframes("transform.scale", start: unit.effectStart, duration: unit.effectDuration, times: times, values: values), forKey: "swell")
            }
            if text.animated {
                // Words start 4 px low and rise over 700 ms, easing out as (1 - progress)².
                let lift: CABasicAnimation = CABasicAnimation(keyPath: "transform.translation.y")
                lift.fromValue = 4 / line.scale
                lift.toValue = 0
                lift.beginTime = AccompanistLayerView.seconds(unit.rise)
                lift.duration = 0.7
                lift.timingFunction = CAMediaTimingFunction(controlPoints: 1.0 / 3, 2.0 / 3, 2.0 / 3, 1)
                lift.fillMode = CAMediaTimingFillMode.both
                lift.isRemovedOnCompletion = false
                rise.add(lift, forKey: "rise")
            }
            rise.addSublayer(body)
            words.addSublayer(rise)
        }
        // The fill: lit to its centre and 20 % past it, the captions on their own track below the words.
        let margin: CGFloat = AccompanistTextView.margin
        let mask: CALayer = CALayer()
        mask.frame = words.bounds.insetBy(dx: -margin, dy: -margin)
        let upper: CGFloat = row.captioned ? margin + line.top + text.rowHeight : mask.bounds.height
        mask.addSublayer(sweep(line, y: 0, height: upper) { (time: Double) -> CGFloat in
            AccompanistLayout.sweepCentre(of: row, at: time, fade: text.fade, rtl: text.rtl)
        })
        if row.captioned {
            mask.addSublayer(sweep(line, y: upper, height: mask.bounds.height - upper) { (time: Double) -> CGFloat in
                AccompanistLayout.captionSweepCentre(of: row, at: time, fade: text.fade, rtl: text.rtl)
            })
        }
        words.mask = PerfMonitor.shared.off == PerfEffect.fill ? nil : mask
    }

    /// A band of the fill, its soft edge one "M" wide moved along the centre the SwiftUI row computes: that
    /// is straight between the units' starts and ends, so it is followed exactly from them.
    private func sweep(_ line: AccompanistLayerRow, y: CGFloat, height: CGFloat, centre: @escaping (Double) -> CGFloat) -> CALayer {
        let row: AccompanistRow = line.row
        let fade: CGFloat = line.text.fade
        let margin: CGFloat = AccompanistTextView.margin
        let rtl: Bool = line.text.rtl
        let width: CGFloat = 4 * (row.width + 2 * margin + fade)
        let lit: CGColor = UIColor.white.cgColor
        let unlit: CGColor = UIColor.white.withAlphaComponent(0.2).cgColor
        let gradient: CAGradientLayer = CAGradientLayer()
        gradient.colors = rtl ? [unlit, lit] : [lit, unlit]
        gradient.startPoint = CGPoint(x: (width - fade) / 2 / width, y: 0.5)
        gradient.endPoint = CGPoint(x: (width + fade) / 2 / width, y: 0.5)
        gradient.bounds = CGRect(x: 0, y: 0, width: width, height: height)
        // Once the row is sung it is drawn unmasked, all lit.
        let done: CGFloat = rtl ? -margin - fade : row.width + margin + fade
        func x(_ time: Double) -> CGFloat {
            (time >= row.sweepEnd ? done : centre(time)) + margin
        }
        var marks: [Double] = Array(Set(row.units.flatMap { (unit: AccompanistUnit) -> [Double] in [unit.start, unit.end] } + [row.sweepEnd])).sorted()
        if marks.isEmpty {
            marks = [row.sweepEnd]
        }
        var times: [Double] = []
        var values: [Double] = []
        for mark in marks {
            for time in [mark - 0.01, mark] {
                times.append(max(time, times.last ?? time))
                values.append(Double(x(time)))
            }
        }
        gradient.position = CGPoint(x: x(marks[marks.count - 1]), y: y + height / 2)
        let first: Double = times[0]
        let span: Double = max(0.01, times[times.count - 1] - first)
        gradient.add(AccompanistLayerView.keyframes("position.x", start: first, duration: span, times: times.map { (time: Double) -> Double in (time - first) / span }, values: values, exact: true), forKey: "sweep")
        return gradient
    }

    private static func keyframes(_ keyPath: String, start: Double, duration: Double, times: [Double], values: [Double], exact: Bool = false) -> CAKeyframeAnimation {
        let animation: CAKeyframeAnimation = CAKeyframeAnimation(keyPath: keyPath)
        animation.values = values
        animation.keyTimes = times.map { (time: Double) -> NSNumber in NSNumber(value: time) }
        animation.beginTime = seconds(start)
        animation.duration = (exact ? duration : max(1, duration)) / 1000
        animation.calculationMode = CAAnimationCalculationMode.linear
        animation.fillMode = CAMediaTimingFillMode.both
        animation.isRemovedOnCompletion = false
        return animation
    }

    /// Text as SwiftUI sets it: centred in `band` when there is one, else from `y`; cut to `clip` points
    /// wide when given, the text drawn `x` into it.
    private static func label(_ string: String, font: UIFont, ink: UIColor, scale: CGFloat, x: CGFloat, y: CGFloat, band: CGFloat?, clip: CGFloat?) -> CALayer {
        let attributes: [NSAttributedString.Key: Any] = [NSAttributedString.Key.font: font, NSAttributedString.Key.foregroundColor: ink]
        let measured: CGSize = (string as NSString).size(withAttributes: attributes)
        let size: CGSize = CGSize(width: ceil(measured.width), height: ceil(measured.height))
        let top: CGFloat = band.map { (band: CGFloat) -> CGFloat in y + (band - size.height) / 2 } ?? y
        let frame: CGRect = clip.map { (clip: CGFloat) -> CGRect in CGRect(x: 0, y: top, width: clip, height: size.height) }
            ?? CGRect(x: x, y: top, width: size.width, height: size.height)
        let format: UIGraphicsImageRendererFormat = UIGraphicsImageRendererFormat()
        format.scale = scale
        format.opaque = false
        let image: UIImage = UIGraphicsImageRenderer(size: frame.size, format: format).image { (_: UIGraphicsImageRendererContext) in
            (string as NSString).draw(at: CGPoint(x: clip == nil ? 0 : x, y: 0), withAttributes: attributes)
        }
        let layer: CALayer = CALayer()
        layer.frame = frame
        layer.contents = image.cgImage
        layer.contentsScale = scale
        return layer
    }
}

/// Three dots that breathe through a break, on the side of the line after it.
private struct AccompanistDots: View {
    let start: Double
    let end: Double
    let rightAligned: Bool
    let height: CGFloat
    let spacing: CGFloat
    let running: Bool
    let ink: Color
    let clock: AccompanistClock

    /// Whether the row is open, once the time has said so: until then it is as the break is when it appears.
    @State private var open: Bool?

    private static let count: Int = 3
    private static let diameter: CGFloat = 16
    private static let gap: CGFloat = 12
    /// The row opens and closes over this much of the song, in ms.
    private static let ramp: Double = 220

    var body: some View {
        let dots: BreathingDots = BreathingDots(durationMs: end - start)
        if PerfMonitor.shared.off == PerfEffect.dots {
            TimelineView(.animation(paused: !running)) { context in
                let time: Double = clock.ms(at: context.date) - start
                drawn(dots, at: time)
                    .padding(.bottom, spacing)
                    .frame(height: (height + spacing) * CGFloat(dots.visibility(time: time)), alignment: .top)
            }
        } else {
            let now: Double = clock.ms(at: Date.now) - start
            let isOpen: Bool = open ?? (now >= AccompanistDots.ramp && now < end - start - AccompanistDots.ramp)
            // The dots are drawn on every frame, but the row changes height only as it opens and closes. Over a
            // clear view of that height the frames take no part in the list's layout: with the height set by
            // the timeline, every frame of a break had SwiftUI go over the layout of every line (52d7571's sweep,
            // windows 6 and 7: 34 and 33 % of the main thread's samples were AttributeGraph's own, where they
            // are 14 to 21 % while a line is sung). The dots are not cut while the row opens or closes.
            Color.clear
                .frame(height: isOpen ? height + spacing : 0)
                .overlay(alignment: .top) {
                    TimelineView(.animation(paused: !running)) { context in
                        let time: Double = clock.ms(at: context.date) - start
                        let _ = settle(time, from: isOpen)
                        drawn(dots, at: time)
                    }
                }
        }
    }

    /// Opens the row as the break begins and closes it over its last 220 ms, on BreathingDots.visibility's curve.
    private func settle(_ time: Double, from isOpen: Bool) {
        let wanted: Bool = time >= 0 && time < end - start - AccompanistDots.ramp
        guard wanted != isOpen else { return }
        // Well inside the break (the lyrics just opened, a seek) the row is there at once.
        let ramping: Bool = !wanted || time < AccompanistDots.ramp
        let seconds: Double = AccompanistDots.ramp / 1000 / Double(max(0.1, IosPlayerController.shared.speed))
        Task { @MainActor in
            // The curve of smoothstep, t * t * (3 - 2 * t).
            withAnimation(ramping ? Animation.timingCurve(1.0 / 3, 0, 2.0 / 3, 1, duration: seconds) : nil) {
                open = wanted
            }
        }
    }

    private func drawn(_ dots: BreathingDots, at time: Double) -> some View {
        let scale: CGFloat = CGFloat(dots.scale(time: time))
        let alpha: Double = dots.alpha(time: time)
        return Canvas { (canvas: inout GraphicsContext, size: CGSize) in
            guard scale > 0, alpha > 0 else { return }
            let count: Int = AccompanistDots.count
            let diameter: CGFloat = AccompanistDots.diameter
            let total: CGFloat = diameter * CGFloat(count) + AccompanistDots.gap * CGFloat(count - 1)
            let origin: CGFloat = rightAligned ? size.width - total : 0
            let centre: CGFloat = origin + total / 2
            let radius: CGFloat = diameter / 2 * scale
            for index in 0..<count {
                // The dots also draw together as they shrink.
                let x: CGFloat = origin + diameter / 2 + (diameter + AccompanistDots.gap) * CGFloat(index)
                let centreX: CGFloat = centre + (x - centre) * scale
                let circle: CGRect = CGRect(x: centreX - radius, y: size.height / 2 - radius, width: radius * 2, height: radius * 2)
                let opacity: Double = alpha * dots.dotAlpha(index: Int32(index), time: time)
                canvas.fill(Path(ellipseIn: circle), with: .color(ink.opacity(opacity)))
            }
        }
        .frame(height: height)
    }
}
