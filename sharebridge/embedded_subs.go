package sharebridge

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/asticode/go-astisub"

	"golang.org/x/net/webdav"
)

type embeddedSubTrack struct {
	TrackID      int
	Language     string
	Name         string
	Codec        string
	CodecPrivate string
}

type subCue struct {
	StartMs     int64
	EndMs       int64
	Text        string
	StyleName   string
	InlineStyle *astisub.StyleAttributes
	Lines       []astisub.Line
}

var (
	embeddedSubCacheMu sync.Mutex
	embeddedSubCache   = make(map[string]string)
	embeddedSubKeys    []string
)

const maxEmbeddedSubCacheEntries = 12

func getCachedEmbeddedVTT(key string) (string, bool) {
	embeddedSubCacheMu.Lock()
	defer embeddedSubCacheMu.Unlock()
	v, ok := embeddedSubCache[key]
	return v, ok
}

func putCachedEmbeddedVTT(key, vtt string) {
	embeddedSubCacheMu.Lock()
	defer embeddedSubCacheMu.Unlock()
	if _, exists := embeddedSubCache[key]; !exists {
		if len(embeddedSubKeys) >= maxEmbeddedSubCacheEntries {
			oldest := embeddedSubKeys[0]
			embeddedSubKeys = embeddedSubKeys[1:]
			delete(embeddedSubCache, oldest)
		}
		embeddedSubKeys = append(embeddedSubKeys, key)
	}
	embeddedSubCache[key] = vtt
}

func isEmbeddedSubtitleContainer(filePath string) bool {
	switch strings.ToLower(filepath.Ext(filePath)) {
	case ".mkv", ".webm", ".mp4", ".m4v", ".mov":
		return true
	default:
		return false
	}
}

func probeEmbeddedSubtitles(rs io.ReadSeeker, filePath string) []embeddedSubTrack {
	switch strings.ToLower(filepath.Ext(filePath)) {
	case ".mkv", ".webm":
		return probeMKVSubtitles(rs)
	case ".mp4", ".m4v", ".mov":
		return probeMP4Subtitles(rs)
	default:
		return nil
	}
}

func extractEmbeddedSubtitleVTT(rs io.ReadSeeker, filePath string, trackID int) (string, error) {
	switch strings.ToLower(filepath.Ext(filePath)) {
	case ".mkv", ".webm":
		return extractMKVSubtitleVTT(rs, trackID)
	case ".mp4", ".m4v", ".mov":
		return extractMP4SubtitleVTT(rs, trackID)
	default:
		return "", fmt.Errorf("unsupported container for embedded subtitles: %s", filepath.Ext(filePath))
	}
}

func handleEmbeddedSubtitleVtt(w http.ResponseWriter, r *http.Request, fs webdav.FileSystem, cleanPath string) {
	trackStr := strings.TrimSpace(r.URL.Query().Get("track"))
	trackID, err := strconv.Atoi(trackStr)
	if err != nil || trackID <= 0 {
		http.Error(w, "Invalid subtitle track parameter", http.StatusBadRequest)
		return
	}

	ctx := r.Context()
	f, err := fs.OpenFile(ctx, cleanPath, os.O_RDONLY, 0)
	if err != nil {
		http.Error(w, "Video file not found", http.StatusNotFound)
		return
	}
	defer f.Close()

	fi, err := f.Stat()
	if err != nil || fi.IsDir() {
		http.Error(w, "Invalid video file", http.StatusBadRequest)
		return
	}

	cacheKey := fmt.Sprintf("%s|%d|%d|%d", cleanPath, fi.Size(), fi.ModTime().UnixNano(), trackID)
	vtt, ok := getCachedEmbeddedVTT(cacheKey)
	if !ok {
		vtt, err = extractEmbeddedSubtitleVTT(f, cleanPath, trackID)
		if err != nil {
			http.Error(w, fmt.Sprintf("Failed to extract subtitle track: %v", err), http.StatusNotFound)
			return
		}
		putCachedEmbeddedVTT(cacheKey, vtt)
	}

	w.Header().Set("Content-Type", "text/vtt; charset=utf-8")
	w.Header().Set("Access-Control-Allow-Origin", "*")
	w.Header().Set("Cache-Control", "public, max-age=3600")
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write([]byte(vtt))
}

func formatEmbeddedTrackLabel(t embeddedSubTrack, fallbackIdx int) (string, string) {
	lang := normalizeLangCode(t.Language)
	langDisplay := languageDisplayName(lang)
	name := strings.TrimSpace(t.Name)
	var label string
	switch {
	case name != "" && langDisplay != "" && !strings.EqualFold(name, langDisplay):
		label = fmt.Sprintf("%s (%s) [Embedded]", name, langDisplay)
	case name != "":
		label = fmt.Sprintf("%s [Embedded]", name)
	case langDisplay != "":
		label = fmt.Sprintf("%s [Embedded]", langDisplay)
	default:
		label = fmt.Sprintf("Track %d [Embedded]", fallbackIdx)
	}
	return lang, label
}

func normalizeLangCode(code string) string {
	c := strings.ToLower(strings.TrimSpace(code))
	switch c {
	case "", "und", "undetermined":
		return "en"
	case "eng":
		return "en"
	case "spa":
		return "es"
	case "fre", "fra":
		return "fr"
	case "ger", "deu":
		return "de"
	case "hin":
		return "hi"
	case "jpn":
		return "ja"
	case "chi", "zho":
		return "zh"
	case "kor":
		return "ko"
	case "ita":
		return "it"
	case "por":
		return "pt"
	case "rus":
		return "ru"
	case "ara":
		return "ar"
	default:
		if len(c) > 2 {
			return c[:2]
		}
		return c
	}
}

func languageDisplayName(code string) string {
	switch strings.ToLower(code) {
	case "en":
		return "English"
	case "es":
		return "Spanish"
	case "fr":
		return "French"
	case "de":
		return "German"
	case "hi":
		return "Hindi"
	case "ja":
		return "Japanese"
	case "zh":
		return "Chinese"
	case "ko":
		return "Korean"
	case "it":
		return "Italian"
	case "pt":
		return "Portuguese"
	case "ru":
		return "Russian"
	case "ar":
		return "Arabic"
	default:
		return strings.ToUpper(code)
	}
}

type assTrackMeta struct {
	PlayResX      int
	PlayResY      int
	StyleAlignMap map[string]int
}

func parseASSCodecPrivate(raw string) assTrackMeta {
	meta := assTrackMeta{
		PlayResX:      384,
		PlayResY:      288,
		StyleAlignMap: make(map[string]int),
	}
	if strings.TrimSpace(raw) == "" {
		return meta
	}
	var section string
	var styleFormat []string
	lines := strings.Split(strings.ReplaceAll(raw, "\r\n", "\n"), "\n")
	for _, ln := range lines {
		ln = strings.TrimSpace(ln)
		if ln == "" || strings.HasPrefix(ln, ";") {
			continue
		}
		if strings.HasPrefix(ln, "[") && strings.HasSuffix(ln, "]") {
			section = strings.ToLower(ln[1 : len(ln)-1])
			continue
		}
		switch section {
		case "script info":
			if idx := strings.Index(ln, ":"); idx > 0 {
				k := strings.ToLower(strings.TrimSpace(ln[:idx]))
				v := strings.TrimSpace(ln[idx+1:])
				if n, err := strconv.Atoi(v); err == nil && n > 0 {
					if k == "playresx" {
						meta.PlayResX = n
					} else if k == "playresy" {
						meta.PlayResY = n
					}
				}
			}
		case "v4 styles", "v4+ styles", "v4 styles+":
			lower := strings.ToLower(ln)
			if strings.HasPrefix(lower, "format:") {
				parts := strings.Split(ln[len("format:"):], ",")
				styleFormat = styleFormat[:0]
				for _, p := range parts {
					styleFormat = append(styleFormat, strings.ToLower(strings.TrimSpace(p)))
				}
			} else if strings.HasPrefix(lower, "style:") && len(styleFormat) > 0 {
				vals := strings.Split(ln[len("style:"):], ",")
				var sName string
				var sAlign int
				for i, col := range styleFormat {
					if i >= len(vals) {
						break
					}
					v := strings.TrimSpace(vals[i])
					if col == "name" {
						sName = strings.TrimPrefix(v, "*")
					} else if col == "alignment" {
						if a, err := strconv.Atoi(v); err == nil {
							if section == "v4 styles" {
								a = convertLegacyASSAlign(a)
							}
							sAlign = a
						}
					}
				}
				if sName != "" && sAlign >= 1 && sAlign <= 9 {
					meta.StyleAlignMap[sName] = sAlign
				}
			}
		}
	}
	return meta
}

func convertLegacyASSAlign(a int) int {
	switch a {
	case 1, 2, 3:
		return a
	case 5, 6, 7:
		return a + 2
	case 9, 10, 11:
		return a - 5
	default:
		return 2
	}
}

var (
	assOverrideBlockRegex = regexp.MustCompile(`\{\s*\\[^}]*\}`)
	assAnyBraceRegex      = regexp.MustCompile(`\{[^}]*\}`)
	assTagItemRegex       = regexp.MustCompile(`\\([0-9]?[a-zA-Z]+)(\([^)]*\)|[^\\]*)`)
	assNumPrefixRegex     = regexp.MustCompile(`^[-+]?[0-9]*\.?[0-9]+`)
	assPosArgsRegex       = regexp.MustCompile(`^\(\s*([-+]?[0-9]*\.?[0-9]+)\s*,\s*([-+]?[0-9]*\.?[0-9]+)`)
	srtSimpleTagRegex     = regexp.MustCompile(`(?i)<(\/)?(i|b|u)>`)
)

func splitMKVASSBlockPayload(raw string) (styleName string, body string) {
	// Matroska S_TEXT/ASS block text format:
	// ReadOrder,Layer,Style,Name,MarginL,MarginR,MarginV,Effect,Text
	parts := strings.SplitN(raw, ",", 9)
	if len(parts) == 9 {
		styleName = strings.TrimPrefix(strings.TrimSpace(parts[2]), "*")
		body = parts[8]
		return styleName, body
	}
	return "", raw
}

func cleanASSText(raw string) string {
	_, body := splitMKVASSBlockPayload(raw)
	body = strings.ReplaceAll(body, `\N`, "\n")
	body = strings.ReplaceAll(body, `\n`, "\n")
	body = strings.ReplaceAll(body, `\h`, " ")
	body = assAnyBraceRegex.ReplaceAllString(body, "")
	return strings.TrimSpace(body)
}

func applyAlignmentToWebVTTStyle(sa *astisub.StyleAttributes, align int, hasExplicitPos bool) {
	if hasExplicitPos || sa == nil {
		return
	}
	switch align {
	case 7:
		sa.WebVTTAlign = "left"
		sa.WebVTTLine = "8%"
	case 8:
		sa.WebVTTLine = "8%"
	case 9:
		sa.WebVTTAlign = "right"
		sa.WebVTTLine = "8%"
	case 4:
		sa.WebVTTAlign = "left"
		sa.WebVTTLine = "50%"
	case 5:
		sa.WebVTTLine = "50%"
	case 6:
		sa.WebVTTAlign = "right"
		sa.WebVTTLine = "50%"
	case 1:
		sa.WebVTTAlign = "left"
		sa.WebVTTLine = "90%"
	case 3:
		sa.WebVTTAlign = "right"
		sa.WebVTTLine = "90%"
	// align == 2 is default bottom-center -> leave WebVTTLine empty so UI applies user bottom offset cleanly
	}
}

func applyPosCoordsToWebVTTStyle(sa *astisub.StyleAttributes, x, y float64, playResX, playResY int) {
	if sa == nil {
		return
	}
	px := playResX
	py := playResY
	if px <= 0 {
		px = 384
	}
	if py <= 0 {
		py = 288
	}
	// Auto-scale heuristic if PlayRes was omitted (384x288 default) but file uses HD coords
	if x > float64(px)*1.05 || y > float64(py)*1.05 {
		if x > 1280 || y > 720 {
			px, py = 1920, 1080
		} else {
			px, py = 1280, 720
		}
	}
	xPct := (x * 100.0) / float64(px)
	yPct := (y * 100.0) / float64(py)
	if xPct < 5 {
		xPct = 5
	} else if xPct > 95 {
		xPct = 95
	}
	if yPct < 5 {
		yPct = 5
	} else if yPct > 95 {
		yPct = 95
	}
	sa.WebVTTLine = fmt.Sprintf("%d%%", int(yPct+0.5))
	sa.WebVTTPosition = &astisub.WebVTTPosition{
		XPosition: fmt.Sprintf("%d%%", int(xPct+0.5)),
		Alignment: "center",
	}
}

func parseASSBodyToAstisub(body string, meta assTrackMeta, defaultAlign int) ([]astisub.Line, *astisub.StyleAttributes) {
	itemStyle := &astisub.StyleAttributes{}
	align := defaultAlign
	hasExplicitPos := false

	norm := strings.ReplaceAll(body, "\r\n", "\n")
	norm = strings.ReplaceAll(norm, "\\N", "\n")
	norm = strings.ReplaceAll(norm, "\\n", "\n")
	norm = strings.ReplaceAll(norm, "\\h", " ")

	var italic, bold, underline bool
	var drawingMode bool
	var lines []astisub.Line

	for _, rawLine := range strings.Split(norm, "\n") {
		var line astisub.Line
		pos := 0
		matches := assOverrideBlockRegex.FindAllStringIndex(rawLine, -1)
		appendSegment := func(txt string) {
			if drawingMode || txt == "" {
				return
			}
			// Strip any stray non-tag braces cleanly
			cleanTxt := assAnyBraceRegex.ReplaceAllString(txt, "")
			if cleanTxt == "" {
				return
			}
			var liStyle *astisub.StyleAttributes
			if italic || bold || underline {
				var tags []astisub.WebVTTTag
				if bold {
					tags = append(tags, astisub.WebVTTTag{Name: "b"})
				}
				if italic {
					tags = append(tags, astisub.WebVTTTag{Name: "i"})
				}
				if underline {
					tags = append(tags, astisub.WebVTTTag{Name: "u"})
				}
				liStyle = &astisub.StyleAttributes{
					WebVTTItalics:   italic,
					WebVTTBold:      bold,
					WebVTTUnderline: underline,
					WebVTTTags:      tags,
				}
			}
			line.Items = append(line.Items, astisub.LineItem{
				InlineStyle: liStyle,
				Text:        cleanTxt,
			})
		}

		for _, m := range matches {
			if m[0] > pos {
				appendSegment(rawLine[pos:m[0]])
			}
			blockInner := rawLine[m[0]+1 : m[1]-1]
			for _, tm := range assTagItemRegex.FindAllStringSubmatch(blockInner, -1) {
				name := tm[1]
				args := strings.TrimSpace(tm[2])
				switch name {
				case "an":
					if n, err := strconv.Atoi(assNumPrefixRegex.FindString(args)); err == nil && n >= 1 && n <= 9 {
						align = n
					}
				case "a":
					if n, err := strconv.Atoi(assNumPrefixRegex.FindString(args)); err == nil {
						align = convertLegacyASSAlign(n)
					}
				case "pos", "move":
					if pm := assPosArgsRegex.FindStringSubmatch(args); len(pm) == 3 {
						x, errX := strconv.ParseFloat(pm[1], 64)
						y, errY := strconv.ParseFloat(pm[2], 64)
						if errX == nil && errY == nil {
							hasExplicitPos = true
							applyPosCoordsToWebVTTStyle(itemStyle, x, y, meta.PlayResX, meta.PlayResY)
						}
					}
				case "i":
					if n, err := strconv.Atoi(assNumPrefixRegex.FindString(args)); err == nil {
						italic = n != 0
					}
				case "b":
					if n, err := strconv.Atoi(assNumPrefixRegex.FindString(args)); err == nil {
						bold = n != 0
					}
				case "u":
					if n, err := strconv.Atoi(assNumPrefixRegex.FindString(args)); err == nil {
						underline = n != 0
					}
				case "p":
					if n, err := strconv.Atoi(assNumPrefixRegex.FindString(args)); err == nil {
						drawingMode = n > 0
					}
				case "r":
					italic, bold, underline = false, false, false
				}
			}
			pos = m[1]
		}
		if pos < len(rawLine) {
			appendSegment(rawLine[pos:])
		}
		if len(line.Items) > 0 {
			lines = append(lines, line)
		}
	}

	applyAlignmentToWebVTTStyle(itemStyle, align, hasExplicitPos)
	return lines, itemStyle
}

func convertExternalSubtitleToVTT(data []byte, ext string) (string, error) {
	// Normalize CRLF -> LF for consistent parsing across libraries
	cleanBytes := bytes.ReplaceAll(data, []byte("\r\n"), []byte("\n"))
	ext = strings.ToLower(strings.TrimSpace(ext))

	var sub *astisub.Subtitles
	var err error

	switch ext {
	case ".ass", ".ssa":
		sub, err = astisub.ReadFromSSA(bytes.NewReader(cleanBytes))
		if err != nil {
			return "", err
		}
		meta := parseASSCodecPrivate(string(cleanBytes))
		var kept []*astisub.Item
		for _, item := range sub.Items {
			if item == nil {
				continue
			}
			defaultAlign := 2
			if item.Style != nil && item.Style.InlineStyle != nil && item.Style.InlineStyle.SSAAlignment != nil {
				defaultAlign = *item.Style.InlineStyle.SSAAlignment
			} else if item.Style != nil {
				if a, ok := meta.StyleAlignMap[item.Style.ID]; ok {
					defaultAlign = a
				}
			}
			// Reconstruct raw line body preserving inline SSAEffect blocks parsed by go-astisub
			var lineBodies []string
			for _, l := range item.Lines {
				var segs strings.Builder
				for _, li := range l.Items {
					if li.InlineStyle != nil && li.InlineStyle.SSAEffect != "" {
						segs.WriteString(li.InlineStyle.SSAEffect)
					}
					segs.WriteString(li.Text)
				}
				lineBodies = append(lineBodies, segs.String())
			}
			newLines, vttStyle := parseASSBodyToAstisub(strings.Join(lineBodies, "\n"), meta, defaultAlign)
			if len(newLines) == 0 {
				continue
			}
			item.Lines = newLines
			if item.InlineStyle == nil {
				item.InlineStyle = &astisub.StyleAttributes{}
			}
			item.InlineStyle.WebVTTAlign = vttStyle.WebVTTAlign
			item.InlineStyle.WebVTTLine = vttStyle.WebVTTLine
			item.InlineStyle.WebVTTPosition = vttStyle.WebVTTPosition
			kept = append(kept, item)
		}
		sub.Items = kept

	case ".srt":
		sub, err = astisub.ReadFromSRT(bytes.NewReader(cleanBytes))
		if err != nil {
			return "", err
		}
		for _, item := range sub.Items {
			if item == nil || item.InlineStyle == nil {
				continue
			}
			// go-astisub maps SRTPosition 2 (bottom-center) to WebVTTLine="90%".
			// Clear WebVTTLine for standard bottom-center so the WebUI user's Bottom Offset controls it!
			if item.InlineStyle.SRTPosition == 0 || item.InlineStyle.SRTPosition == 2 {
				if item.InlineStyle.WebVTTLine == "90%" {
					item.InlineStyle.WebVTTLine = ""
				}
			}
		}

	default:
		return string(cleanBytes), nil
	}

	if len(sub.Items) == 0 {
		return "WEBVTT - GoShare Stream\n\n", nil
	}
	var out bytes.Buffer
	if err := sub.WriteToWebVTT(&out); err != nil {
		return "", err
	}
	return out.String(), nil
}

func buildWebVTT(cues []subCue) string {
	sort.SliceStable(cues, func(i, j int) bool {
		return cues[i].StartMs < cues[j].StartMs
	})
	sub := astisub.NewSubtitles()
	for i, c := range cues {
		hasLines := len(c.Lines) > 0
		txt := strings.TrimSpace(c.Text)
		if !hasLines && txt == "" {
			continue
		}
		endMs := c.EndMs
		if endMs <= c.StartMs {
			endMs = c.StartMs + 4000
			if i+1 < len(cues) && cues[i+1].StartMs > c.StartMs && cues[i+1].StartMs < endMs {
				endMs = cues[i+1].StartMs
			}
		}
		item := &astisub.Item{
			StartAt:     time.Duration(maxInt64(0, c.StartMs)) * time.Millisecond,
			EndAt:       time.Duration(maxInt64(0, endMs)) * time.Millisecond,
			InlineStyle: c.InlineStyle,
		}
		if hasLines {
			item.Lines = c.Lines
		} else {
			for _, ln := range strings.Split(strings.ReplaceAll(txt, "\r\n", "\n"), "\n") {
				ln = strings.TrimSpace(ln)
				if ln == "" {
					continue
				}
				item.Lines = append(item.Lines, astisub.Line{
					Items: []astisub.LineItem{{Text: ln}},
				})
			}
		}
		if len(item.Lines) > 0 {
			sub.Items = append(sub.Items, item)
		}
	}
	if len(sub.Items) == 0 {
		return "WEBVTT - GoShare Embedded Track\n\n"
	}
	var buf bytes.Buffer
	if err := sub.WriteToWebVTT(&buf); err != nil {
		return "WEBVTT - GoShare Embedded Track\n\n"
	}
	return buf.String()
}

func maxInt64(a, b int64) int64 {
	if a > b {
		return a
	}
	return b
}

// =============================================================================
// Matroska / WebM (EBML) Subtitle Parser & Extractor
// =============================================================================

const (
	ebmlIDHeader         uint32 = 0x1A45DFA3
	ebmlIDSegment        uint32 = 0x18538067
	ebmlIDSeekHead       uint32 = 0x114D9B74
	ebmlIDSeek           uint32 = 0x4DBB
	ebmlIDSeekID         uint32 = 0x53AB
	ebmlIDSeekPosition   uint32 = 0x53AC
	ebmlIDInfo           uint32 = 0x1549A966
	ebmlIDTimestampScale uint32 = 0x2AD7B1
	ebmlIDTracks         uint32 = 0x1654AE6B
	ebmlIDTrackEntry     uint32 = 0xAE
	ebmlIDTrackNumber    uint32 = 0xD7
	ebmlIDTrackType      uint32 = 0x83
	ebmlIDName           uint32 = 0x536E
	ebmlIDLanguage       uint32 = 0x22B59C
	ebmlIDLanguageBCP47  uint32 = 0x22B59D
	ebmlIDCodecID        uint32 = 0x86
	ebmlIDCodecPrivate   uint32 = 0x63A2
	ebmlIDCluster        uint32 = 0x1F43B675
	ebmlIDClusterTime    uint32 = 0xE7
	ebmlIDSimpleBlock    uint32 = 0xA3
	ebmlIDBlockGroup     uint32 = 0xA0
	ebmlIDBlock          uint32 = 0xA1
	ebmlIDBlockDuration  uint32 = 0x9B
)

func readEBMLVintID(r io.Reader) (uint32, int, error) {
	var b [1]byte
	if _, err := io.ReadFull(r, b[:]); err != nil {
		return 0, 0, err
	}
	first := b[0]
	if first == 0 {
		return 0, 0, io.ErrUnexpectedEOF
	}
	length := 1
	mask := byte(0x80)
	for (first & mask) == 0 {
		mask >>= 1
		length++
		if length > 4 {
			return 0, 0, fmt.Errorf("invalid EBML ID length")
		}
	}
	val := uint32(first)
	for i := 1; i < length; i++ {
		if _, err := io.ReadFull(r, b[:]); err != nil {
			return 0, 0, err
		}
		val = (val << 8) | uint32(b[0])
	}
	return val, length, nil
}

func readEBMLVintSize(r io.Reader) (int64, bool, int, error) {
	var b [1]byte
	if _, err := io.ReadFull(r, b[:]); err != nil {
		return 0, false, 0, err
	}
	first := b[0]
	if first == 0 {
		return 0, false, 0, io.ErrUnexpectedEOF
	}
	length := 1
	mask := byte(0x80)
	for (first & mask) == 0 {
		mask >>= 1
		length++
		if length > 8 {
			return 0, false, 0, fmt.Errorf("invalid EBML size length")
		}
	}
	val := uint64(first & (mask - 1))
	allOnes := (first & (mask - 1)) == (mask - 1)
	for i := 1; i < length; i++ {
		if _, err := io.ReadFull(r, b[:]); err != nil {
			return 0, false, 0, err
		}
		if b[0] != 0xFF {
			allOnes = false
		}
		val = (val << 8) | uint64(b[0])
	}
	return int64(val), allOnes, length, nil
}

func readSliceVint(data []byte) (int64, int, bool) {
	if len(data) == 0 || data[0] == 0 {
		return 0, 0, false
	}
	first := data[0]
	length := 1
	mask := byte(0x80)
	for (first & mask) == 0 {
		mask >>= 1
		length++
		if length > 8 || length > len(data) {
			return 0, 0, false
		}
	}
	val := uint64(first & (mask - 1))
	for i := 1; i < length; i++ {
		val = (val << 8) | uint64(data[i])
	}
	return int64(val), length, true
}

func decodeUintBE(b []byte) uint64 {
	var v uint64
	for _, x := range b {
		v = (v << 8) | uint64(x)
	}
	return v
}

func parseMKVTracksPayload(payload []byte) []embeddedSubTrack {
	var tracks []embeddedSubTrack
	r := bytes.NewReader(payload)
	for r.Len() > 0 {
		id, _, err := readEBMLVintID(r)
		if err != nil {
			break
		}
		sz, unknown, _, err := readEBMLVintSize(r)
		if err != nil || unknown || sz < 0 || int(sz) > r.Len() {
			break
		}
		entryBytes := make([]byte, sz)
		if _, err := io.ReadFull(r, entryBytes); err != nil {
			break
		}
		if id != ebmlIDTrackEntry {
			continue
		}

		er := bytes.NewReader(entryBytes)
		var trackNum int
		var trackType uint64
		var codecID, lang, langBCP, name, codecPrivate string
		for er.Len() > 0 {
			cid, _, err := readEBMLVintID(er)
			if err != nil {
				break
			}
			csz, cunk, _, err := readEBMLVintSize(er)
			if err != nil || cunk || csz < 0 || int(csz) > er.Len() {
				break
			}
			val := make([]byte, csz)
			if _, err := io.ReadFull(er, val); err != nil {
				break
			}
			switch cid {
			case ebmlIDTrackNumber:
				trackNum = int(decodeUintBE(val))
			case ebmlIDTrackType:
				trackType = decodeUintBE(val)
			case ebmlIDCodecID:
				codecID = strings.TrimRight(string(val), "\x00")
			case ebmlIDCodecPrivate:
				codecPrivate = string(val)
			case ebmlIDLanguage:
				lang = strings.TrimRight(string(val), "\x00")
			case ebmlIDLanguageBCP47:
				langBCP = strings.TrimRight(string(val), "\x00")
			case ebmlIDName:
				name = strings.TrimRight(string(val), "\x00")
			}
		}

		// 0x11 (17) is Subtitle in Matroska spec; limit to text codecs renderable as WebVTT
		if trackType == 0x11 && trackNum > 0 && isSupportedMKVTextCodec(codecID) {
			effectiveLang := langBCP
			if effectiveLang == "" {
				effectiveLang = lang
			}
			tracks = append(tracks, embeddedSubTrack{
				TrackID:      trackNum,
				Language:     effectiveLang,
				Name:         name,
				Codec:        codecID,
				CodecPrivate: codecPrivate,
			})
		}
	}
	return tracks
}

func isSupportedMKVTextCodec(codecID string) bool {
	switch strings.ToUpper(strings.TrimSpace(codecID)) {
	case "S_TEXT/UTF8", "S_TEXT/ASCII", "S_TEXT/ASS", "S_TEXT/SSA", "S_TEXT/WEBVTT":
		return true
	default:
		return false
	}
}

func parseMKVSeekHeadTracksOffset(payload []byte) (int64, bool) {
	r := bytes.NewReader(payload)
	for r.Len() > 0 {
		id, _, err := readEBMLVintID(r)
		if err != nil {
			break
		}
		sz, unknown, _, err := readEBMLVintSize(r)
		if err != nil || unknown || sz < 0 || int(sz) > r.Len() {
			break
		}
		sub := make([]byte, sz)
		if _, err := io.ReadFull(r, sub); err != nil {
			break
		}
		if id != ebmlIDSeek {
			continue
		}
		sr := bytes.NewReader(sub)
		var targetID uint64
		var pos int64 = -1
		for sr.Len() > 0 {
			sid, _, err := readEBMLVintID(sr)
			if err != nil {
				break
			}
			ssz, sunk, _, err := readEBMLVintSize(sr)
			if err != nil || sunk || ssz < 0 || int(ssz) > sr.Len() {
				break
			}
			sval := make([]byte, ssz)
			if _, err := io.ReadFull(sr, sval); err != nil {
				break
			}
			if sid == ebmlIDSeekID {
				targetID = decodeUintBE(sval)
			} else if sid == ebmlIDSeekPosition {
				pos = int64(decodeUintBE(sval))
			}
		}
		if uint32(targetID) == ebmlIDTracks && pos >= 0 {
			return pos, true
		}
	}
	return 0, false
}

func parseMKVTimestampScale(payload []byte) int64 {
	r := bytes.NewReader(payload)
	for r.Len() > 0 {
		id, _, err := readEBMLVintID(r)
		if err != nil {
			break
		}
		sz, unknown, _, err := readEBMLVintSize(r)
		if err != nil || unknown || sz < 0 || int(sz) > r.Len() {
			break
		}
		val := make([]byte, sz)
		if _, err := io.ReadFull(r, val); err != nil {
			break
		}
		if id == ebmlIDTimestampScale {
			return int64(decodeUintBE(val))
		}
	}
	return 1000000
}

func probeMKVSubtitles(rs io.ReadSeeker) []embeddedSubTrack {
	if _, err := rs.Seek(0, io.SeekStart); err != nil {
		return nil
	}
	var segmentDataStart int64
	var tracksRelOffset int64 = -1

	// Locate Segment
	for i := 0; i < 8; i++ {
		id, _, err := readEBMLVintID(rs)
		if err != nil {
			return nil
		}
		sz, unknown, _, err := readEBMLVintSize(rs)
		if err != nil {
			return nil
		}
		cur, _ := rs.Seek(0, io.SeekCurrent)
		if id == ebmlIDSegment {
			segmentDataStart = cur
			break
		}
		if unknown || sz < 0 {
			return nil
		}
		if _, err := rs.Seek(sz, io.SeekCurrent); err != nil {
			return nil
		}
	}
	if segmentDataStart == 0 {
		return nil
	}

	// Scan top-level Segment elements until Cluster
	for i := 0; i < 64; i++ {
		id, _, err := readEBMLVintID(rs)
		if err != nil {
			break
		}
		sz, unknown, _, err := readEBMLVintSize(rs)
		if err != nil {
			break
		}
		if id == ebmlIDTracks && !unknown && sz > 0 && sz < 8*1024*1024 {
			buf := make([]byte, sz)
			if _, err := io.ReadFull(rs, buf); err == nil {
				return parseMKVTracksPayload(buf)
			}
			break
		}
		if id == ebmlIDSeekHead && !unknown && sz > 0 && sz < 1024*1024 {
			buf := make([]byte, sz)
			if _, err := io.ReadFull(rs, buf); err == nil {
				if pos, ok := parseMKVSeekHeadTracksOffset(buf); ok {
					tracksRelOffset = pos
				}
			}
			continue
		}
		if id == ebmlIDCluster {
			break
		}
		if unknown || sz < 0 {
			break
		}
		if _, err := rs.Seek(sz, io.SeekCurrent); err != nil {
			break
		}
	}

	if tracksRelOffset >= 0 {
		if _, err := rs.Seek(segmentDataStart+tracksRelOffset, io.SeekStart); err == nil {
			id, _, err := readEBMLVintID(rs)
			if err == nil && id == ebmlIDTracks {
				sz, unknown, _, err := readEBMLVintSize(rs)
				if err == nil && !unknown && sz > 0 && sz < 8*1024*1024 {
					buf := make([]byte, sz)
					if _, err := io.ReadFull(rs, buf); err == nil {
						return parseMKVTracksPayload(buf)
					}
				}
			}
		}
	}
	return nil
}

func extractMKVSubtitleVTT(rs io.ReadSeeker, targetTrack int) (string, error) {
	tracks := probeMKVSubtitles(rs)
	var targetCodec string
	var assMeta assTrackMeta
	for _, t := range tracks {
		if t.TrackID == targetTrack {
			targetCodec = strings.ToUpper(strings.TrimSpace(t.Codec))
			assMeta = parseASSCodecPrivate(t.CodecPrivate)
			break
		}
	}
	if targetCodec == "" {
		return "", fmt.Errorf("subtitle track %d not found", targetTrack)
	}

	if _, err := rs.Seek(0, io.SeekStart); err != nil {
		return "", err
	}
	var segmentEnd int64 = -1
	for i := 0; i < 8; i++ {
		id, _, err := readEBMLVintID(rs)
		if err != nil {
			return "", err
		}
		sz, unknown, _, err := readEBMLVintSize(rs)
		if err != nil {
			return "", err
		}
		cur, _ := rs.Seek(0, io.SeekCurrent)
		if id == ebmlIDSegment {
			if !unknown && sz > 0 {
				segmentEnd = cur + sz
			}
			break
		}
		if unknown || sz < 0 {
			return "", io.ErrUnexpectedEOF
		}
		if _, err := rs.Seek(sz, io.SeekCurrent); err != nil {
			return "", err
		}
	}

	var timestampScale int64 = 1000000
	var cues []subCue

	for {
		if segmentEnd > 0 {
			if pos, err := rs.Seek(0, io.SeekCurrent); err != nil || pos >= segmentEnd {
				break
			}
		}
		id, _, err := readEBMLVintID(rs)
		if err != nil {
			break
		}
		sz, unknown, _, err := readEBMLVintSize(rs)
		if err != nil {
			break
		}
		elemStart, _ := rs.Seek(0, io.SeekCurrent)

		switch id {
		case ebmlIDInfo:
			if !unknown && sz > 0 && sz < 1024*1024 {
				buf := make([]byte, sz)
				if _, err := io.ReadFull(rs, buf); err == nil {
					if sc := parseMKVTimestampScale(buf); sc > 0 {
						timestampScale = sc
					}
				}
			} else if !unknown && sz >= 0 {
				_, _ = rs.Seek(sz, io.SeekCurrent)
			}
		case ebmlIDCluster:
			clusterEnd := int64(-1)
			if !unknown && sz >= 0 {
				clusterEnd = elemStart + sz
			}
			var clusterTimeUnits int64
			for {
				if clusterEnd > 0 {
					if pos, err := rs.Seek(0, io.SeekCurrent); err != nil || pos >= clusterEnd {
						break
					}
				}
				// Peek or read next element inside Cluster
				posBefore, _ := rs.Seek(0, io.SeekCurrent)
				cid, _, err := readEBMLVintID(rs)
				if err != nil {
					break
				}
				if cid == ebmlIDCluster {
					// Unknown-sized cluster ended when next Cluster starts
					_, _ = rs.Seek(posBefore, io.SeekStart)
					break
				}
				csz, cunk, _, err := readEBMLVintSize(rs)
				if err != nil {
					break
				}
				childStart, _ := rs.Seek(0, io.SeekCurrent)

				switch cid {
				case ebmlIDClusterTime:
					if !cunk && csz > 0 && csz <= 8 {
						buf := make([]byte, csz)
						if _, err := io.ReadFull(rs, buf); err == nil {
							clusterTimeUnits = int64(decodeUintBE(buf))
						}
					}
				case ebmlIDSimpleBlock:
					if cue, ok := parseMKVBlockReader(rs, csz, targetTrack, clusterTimeUnits, timestampScale, targetCodec, assMeta); ok {
						cues = append(cues, cue)
					} else if !cunk && csz >= 0 {
						_, _ = rs.Seek(childStart+csz, io.SeekStart)
					}
				case ebmlIDBlockGroup:
					if !cunk && csz > 0 && csz < 2*1024*1024 {
						if cue, ok := parseMKVBlockGroup(rs, childStart+csz, targetTrack, clusterTimeUnits, timestampScale, targetCodec, assMeta); ok {
							cues = append(cues, cue)
						}
						_, _ = rs.Seek(childStart+csz, io.SeekStart)
					} else if !cunk && csz >= 0 {
						_, _ = rs.Seek(childStart+csz, io.SeekStart)
					}
				default:
					if cunk || csz < 0 {
						break
					}
					_, _ = rs.Seek(childStart+csz, io.SeekStart)
				}
			}
		default:
			if unknown || sz < 0 {
				return buildWebVTT(cues), nil
			}
			if _, err := rs.Seek(elemStart+sz, io.SeekStart); err != nil {
				break
			}
		}
	}

	return buildWebVTT(cues), nil
}

func parseMKVBlockReader(rs io.ReadSeeker, blockSize int64, targetTrack int, clusterTimeUnits, timestampScale int64, codec string, assMeta assTrackMeta) (subCue, bool) {
	if blockSize < 4 || blockSize > 2*1024*1024 {
		return subCue{}, false
	}
	var hdr [12]byte
	peekLen := int64(len(hdr))
	if blockSize < peekLen {
		peekLen = blockSize
	}
	if _, err := io.ReadFull(rs, hdr[:peekLen]); err != nil {
		return subCue{}, false
	}
	trackNum, vintLen, ok := readSliceVint(hdr[:peekLen])
	if !ok || int(trackNum) != targetTrack || int64(vintLen+3) > blockSize {
		return subCue{}, false
	}

	// Read remaining payload for this subtitle block
	rem := make([]byte, blockSize-peekLen)
	if len(rem) > 0 {
		if _, err := io.ReadFull(rs, rem); err != nil {
			return subCue{}, false
		}
	}
	full := append(hdr[:peekLen], rem...)
	relTime := int16(binary.BigEndian.Uint16(full[vintLen : vintLen+2]))
	rawText := string(full[vintLen+3:])
	startMs := ((clusterTimeUnits + int64(relTime)) * timestampScale) / 1000000
	cue, ok := buildMKVCue(startMs, rawText, codec, assMeta)
	return cue, ok
}

func parseMKVBlockGroup(rs io.ReadSeeker, groupEnd int64, targetTrack int, clusterTimeUnits, timestampScale int64, codec string, assMeta assTrackMeta) (subCue, bool) {
	var hasCue bool
	var cue subCue
	var durationUnits int64 = -1

	for {
		pos, err := rs.Seek(0, io.SeekCurrent)
		if err != nil || pos >= groupEnd {
			break
		}
		cid, _, err := readEBMLVintID(rs)
		if err != nil {
			break
		}
		csz, cunk, _, err := readEBMLVintSize(rs)
		if err != nil || cunk || csz < 0 {
			break
		}
		cstart, _ := rs.Seek(0, io.SeekCurrent)
		switch cid {
		case ebmlIDBlock:
			c, ok := parseMKVBlockReader(rs, csz, targetTrack, clusterTimeUnits, timestampScale, codec, assMeta)
			if !ok {
				// Not our target track -> skip rest of BlockGroup quickly!
				_, _ = rs.Seek(groupEnd, io.SeekStart)
				return subCue{}, false
			}
			cue = c
			hasCue = true
		case ebmlIDBlockDuration:
			if csz > 0 && csz <= 8 {
				buf := make([]byte, csz)
				if _, err := io.ReadFull(rs, buf); err == nil {
					durationUnits = int64(decodeUintBE(buf))
				}
			}
		}
		_, _ = rs.Seek(cstart+csz, io.SeekStart)
	}

	if hasCue && durationUnits > 0 {
		cue.EndMs = cue.StartMs + (durationUnits*timestampScale)/1000000
	}
	return cue, hasCue
}

func buildMKVCue(startMs int64, raw, codec string, assMeta assTrackMeta) (subCue, bool) {
	raw = strings.TrimRight(raw, "\x00")
	switch codec {
	case "S_TEXT/ASS", "S_TEXT/SSA":
		styleName, body := splitMKVASSBlockPayload(raw)
		defaultAlign := 2
		if a, ok := assMeta.StyleAlignMap[styleName]; ok {
			defaultAlign = a
		}
		lines, style := parseASSBodyToAstisub(body, assMeta, defaultAlign)
		if len(lines) == 0 {
			return subCue{}, false
		}
		return subCue{StartMs: startMs, Lines: lines, InlineStyle: style, StyleName: styleName}, true
	default:
		// S_TEXT/UTF8, S_TEXT/ASCII, S_TEXT/WEBVTT — support inline {\an8} / <i> / <b> tags too!
		body := strings.TrimSpace(raw)
		if body == "" {
			return subCue{}, false
		}
		body = srtSimpleTagRegex.ReplaceAllStringFunc(body, func(tag string) string {
			lower := strings.ToLower(tag)
			closing := strings.HasPrefix(lower, "</")
			kind := strings.Trim(lower, "</>")
			if closing {
				return "{\\" + kind + "0}"
			}
			return "{\\" + kind + "1}"
		})
		if strings.Contains(body, "{\\") {
			lines, style := parseASSBodyToAstisub(body, assTrackMeta{PlayResX: 384, PlayResY: 288}, 2)
			if len(lines) == 0 {
				return subCue{}, false
			}
			return subCue{StartMs: startMs, Lines: lines, InlineStyle: style}, true
		}
		return subCue{StartMs: startMs, Text: body}, true
	}
}

// =============================================================================
// MP4 / M4V / MOV (ISOBMFF) Subtitle Parser & Extractor (tx3g / wvtt)
// =============================================================================

type mp4SubTrack struct {
	TrackID   int
	Timescale uint32
	Language  string
	Format    string // "tx3g" or "wvtt"
	Durations []sttsEntry
	Samples   []uint32
	Chunks    []uint64
	Stsc      []stscEntry
}

type sttsEntry struct {
	Count uint32
	Delta uint32
}

type stscEntry struct {
	FirstChunk      uint32
	SamplesPerChunk uint32
}

func readBoxHeader(rs io.ReadSeeker, limit int64) (boxType string, dataStart int64, boxEnd int64, ok bool) {
	pos, err := rs.Seek(0, io.SeekCurrent)
	if err != nil || (limit > 0 && pos+8 > limit) {
		return "", 0, 0, false
	}
	var hdr [8]byte
	if _, err := io.ReadFull(rs, hdr[:]); err != nil {
		return "", 0, 0, false
	}
	size := uint64(binary.BigEndian.Uint32(hdr[0:4]))
	boxType = string(hdr[4:8])
	headerLen := int64(8)
	if size == 1 {
		var ext [8]byte
		if _, err := io.ReadFull(rs, ext[:]); err != nil {
			return "", 0, 0, false
		}
		size = binary.BigEndian.Uint64(ext[:])
		headerLen = 16
	} else if size == 0 {
		if limit > 0 {
			size = uint64(limit - pos)
		} else {
			return "", 0, 0, false
		}
	}
	if size < uint64(headerLen) {
		return "", 0, 0, false
	}
	dataStart = pos + headerLen
	boxEnd = pos + int64(size)
	if limit > 0 && boxEnd > limit {
		boxEnd = limit
	}
	return boxType, dataStart, boxEnd, true
}

func findMP4Tracks(rs io.ReadSeeker) []mp4SubTrack {
	totalSize, err := rs.Seek(0, io.SeekEnd)
	if err != nil {
		return nil
	}
	if _, err := rs.Seek(0, io.SeekStart); err != nil {
		return nil
	}

	var moovStart, moovEnd int64
	for {
		typ, ds, be, ok := readBoxHeader(rs, totalSize)
		if !ok {
			break
		}
		if typ == "moov" {
			moovStart, moovEnd = ds, be
			break
		}
		if _, err := rs.Seek(be, io.SeekStart); err != nil {
			break
		}
	}
	if moovEnd == 0 {
		return nil
	}

	var out []mp4SubTrack
	trackCounter := 0
	_, _ = rs.Seek(moovStart, io.SeekStart)
	for {
		typ, ds, be, ok := readBoxHeader(rs, moovEnd)
		if !ok {
			break
		}
		if typ == "trak" {
			trackCounter++
			if tr, matched := parseMP4TrakBox(rs, ds, be, trackCounter); matched {
				out = append(out, tr)
			}
		}
		if _, err := rs.Seek(be, io.SeekStart); err != nil {
			break
		}
	}
	return out
}

func parseMP4TrakBox(rs io.ReadSeeker, start, end int64, trackID int) (mp4SubTrack, bool) {
	tr := mp4SubTrack{TrackID: trackID}
	var handler string
	_, _ = rs.Seek(start, io.SeekStart)

	for {
		typ, ds, be, ok := readBoxHeader(rs, end)
		if !ok {
			break
		}
		if typ == "mdia" {
			_, _ = rs.Seek(ds, io.SeekStart)
			for {
				mtyp, mds, mbe, mok := readBoxHeader(rs, be)
				if !mok {
					break
				}
				switch mtyp {
				case "mdhd":
					tr.Timescale, tr.Language = parseMP4Mdhd(rs, mds, mbe)
				case "hdlr":
					handler = parseMP4Hdlr(rs, mds, mbe)
				case "minf":
					_, _ = rs.Seek(mds, io.SeekStart)
					for {
						ntyp, nds, nbe, nok := readBoxHeader(rs, mbe)
						if !nok {
							break
						}
						if ntyp == "stbl" {
							parseMP4Stbl(rs, nds, nbe, &tr)
						}
						_, _ = rs.Seek(nbe, io.SeekStart)
					}
				}
				_, _ = rs.Seek(mbe, io.SeekStart)
			}
		}
		_, _ = rs.Seek(be, io.SeekStart)
	}

	if (handler == "sbtl" || handler == "text") && (tr.Format == "tx3g" || tr.Format == "wvtt") && tr.Timescale > 0 {
		return tr, true
	}
	return tr, false
}

func parseMP4Mdhd(rs io.ReadSeeker, start, end int64) (uint32, string) {
	sz := end - start
	if sz < 20 || sz > 128 {
		return 0, ""
	}
	buf := make([]byte, sz)
	_, _ = rs.Seek(start, io.SeekStart)
	if _, err := io.ReadFull(rs, buf); err != nil {
		return 0, ""
	}
	version := buf[0]
	var timescale uint32
	var langOff int
	if version == 1 && len(buf) >= 32 {
		timescale = binary.BigEndian.Uint32(buf[20:24])
		langOff = 32
	} else if version == 0 && len(buf) >= 20 {
		timescale = binary.BigEndian.Uint32(buf[12:16])
		langOff = 20
	}
	lang := ""
	if langOff+2 <= len(buf) {
		raw := binary.BigEndian.Uint16(buf[langOff : langOff+2])
		c1 := byte(((raw >> 10) & 0x1F) + 0x60)
		c2 := byte(((raw >> 5) & 0x1F) + 0x60)
		c3 := byte((raw & 0x1F) + 0x60)
		if c1 >= 'a' && c1 <= 'z' && c2 >= 'a' && c2 <= 'z' && c3 >= 'a' && c3 <= 'z' {
			lang = string([]byte{c1, c2, c3})
		}
	}
	return timescale, lang
}

func parseMP4Hdlr(rs io.ReadSeeker, start, end int64) string {
	if end-start < 12 {
		return ""
	}
	var buf [12]byte
	_, _ = rs.Seek(start, io.SeekStart)
	if _, err := io.ReadFull(rs, buf[:]); err != nil {
		return ""
	}
	return string(buf[8:12])
}

func parseMP4Stbl(rs io.ReadSeeker, start, end int64, tr *mp4SubTrack) {
	_, _ = rs.Seek(start, io.SeekStart)
	for {
		typ, ds, be, ok := readBoxHeader(rs, end)
		if !ok {
			break
		}
		sz := be - ds
		if sz > 0 && sz < 8*1024*1024 {
			switch typ {
			case "stsd":
				buf := make([]byte, sz)
				_, _ = rs.Seek(ds, io.SeekStart)
				if _, err := io.ReadFull(rs, buf); err == nil && len(buf) >= 16 {
					fmtStr := string(buf[12:16])
					if fmtStr == "tx3g" || fmtStr == "wvtt" {
						tr.Format = fmtStr
					}
				}
			case "stts":
				buf := make([]byte, sz)
				_, _ = rs.Seek(ds, io.SeekStart)
				if _, err := io.ReadFull(rs, buf); err == nil && len(buf) >= 8 {
					count := int(binary.BigEndian.Uint32(buf[4:8]))
					for i := 0; i < count && 8+(i+1)*8 <= len(buf); i++ {
						off := 8 + i*8
						tr.Durations = append(tr.Durations, sttsEntry{
							Count: binary.BigEndian.Uint32(buf[off : off+4]),
							Delta: binary.BigEndian.Uint32(buf[off+4 : off+8]),
						})
					}
				}
			case "stsc":
				buf := make([]byte, sz)
				_, _ = rs.Seek(ds, io.SeekStart)
				if _, err := io.ReadFull(rs, buf); err == nil && len(buf) >= 8 {
					count := int(binary.BigEndian.Uint32(buf[4:8]))
					for i := 0; i < count && 8+(i+1)*12 <= len(buf); i++ {
						off := 8 + i*12
						tr.Stsc = append(tr.Stsc, stscEntry{
							FirstChunk:      binary.BigEndian.Uint32(buf[off : off+4]),
							SamplesPerChunk: binary.BigEndian.Uint32(buf[off+4 : off+8]),
						})
					}
				}
			case "stsz":
				buf := make([]byte, sz)
				_, _ = rs.Seek(ds, io.SeekStart)
				if _, err := io.ReadFull(rs, buf); err == nil && len(buf) >= 12 {
					sampleSize := binary.BigEndian.Uint32(buf[4:8])
					count := int(binary.BigEndian.Uint32(buf[8:12]))
					if sampleSize > 0 {
						tr.Samples = make([]uint32, count)
						for i := 0; i < count; i++ {
							tr.Samples[i] = sampleSize
						}
					} else {
						for i := 0; i < count && 12+(i+1)*4 <= len(buf); i++ {
							off := 12 + i*4
							tr.Samples = append(tr.Samples, binary.BigEndian.Uint32(buf[off:off+4]))
						}
					}
				}
			case "stco":
				buf := make([]byte, sz)
				_, _ = rs.Seek(ds, io.SeekStart)
				if _, err := io.ReadFull(rs, buf); err == nil && len(buf) >= 8 {
					count := int(binary.BigEndian.Uint32(buf[4:8]))
					for i := 0; i < count && 8+(i+1)*4 <= len(buf); i++ {
						off := 8 + i*4
						tr.Chunks = append(tr.Chunks, uint64(binary.BigEndian.Uint32(buf[off:off+4])))
					}
				}
			case "co64":
				buf := make([]byte, sz)
				_, _ = rs.Seek(ds, io.SeekStart)
				if _, err := io.ReadFull(rs, buf); err == nil && len(buf) >= 8 {
					count := int(binary.BigEndian.Uint32(buf[4:8]))
					for i := 0; i < count && 8+(i+1)*8 <= len(buf); i++ {
						off := 8 + i*8
						tr.Chunks = append(tr.Chunks, binary.BigEndian.Uint64(buf[off:off+8]))
					}
				}
			}
		}
		_, _ = rs.Seek(be, io.SeekStart)
	}
}

func probeMP4Subtitles(rs io.ReadSeeker) []embeddedSubTrack {
	tracks := findMP4Tracks(rs)
	out := make([]embeddedSubTrack, 0, len(tracks))
	for _, t := range tracks {
		out = append(out, embeddedSubTrack{
			TrackID:  t.TrackID,
			Language: t.Language,
			Codec:    t.Format,
		})
	}
	return out
}

func extractMP4SubtitleVTT(rs io.ReadSeeker, targetTrack int) (string, error) {
	tracks := findMP4Tracks(rs)
	var tr *mp4SubTrack
	for i := range tracks {
		if tracks[i].TrackID == targetTrack {
			tr = &tracks[i]
			break
		}
	}
	if tr == nil {
		return "", fmt.Errorf("MP4 subtitle track %d not found", targetTrack)
	}

	// Build flat sample durations
	var deltas []uint32
	for _, e := range tr.Durations {
		for k := uint32(0); k < e.Count && len(deltas) < len(tr.Samples); k++ {
			deltas = append(deltas, e.Delta)
		}
	}

	// Map each sample index -> file offset
	var sampleOffsets []uint64
	for chunkIdx, chunkOff := range tr.Chunks {
		chunkNum := uint32(chunkIdx + 1)
		spc := uint32(1)
		for _, s := range tr.Stsc {
			if s.FirstChunk <= chunkNum {
				spc = s.SamplesPerChunk
			} else {
				break
			}
		}
		curOff := chunkOff
		for s := uint32(0); s < spc && len(sampleOffsets) < len(tr.Samples); s++ {
			idx := len(sampleOffsets)
			sampleOffsets = append(sampleOffsets, curOff)
			curOff += uint64(tr.Samples[idx])
		}
	}

	var cues []subCue
	var tTicks uint64
	for i, sz := range tr.Samples {
		var delta uint32
		if i < len(deltas) {
			delta = deltas[i]
		}
		startMs := int64((tTicks * 1000) / uint64(tr.Timescale))
		tTicks += uint64(delta)
		endMs := int64((tTicks * 1000) / uint64(tr.Timescale))

		if i >= len(sampleOffsets) || sz < 2 || sz > 256*1024 {
			continue
		}
		if _, err := rs.Seek(int64(sampleOffsets[i]), io.SeekStart); err != nil {
			continue
		}
		buf := make([]byte, sz)
		if _, err := io.ReadFull(rs, buf); err != nil {
			continue
		}

		txt := ""
		if tr.Format == "tx3g" {
			tLen := int(binary.BigEndian.Uint16(buf[0:2]))
			if tLen > 0 && 2+tLen <= len(buf) {
				txt = strings.TrimSpace(string(buf[2 : 2+tLen]))
			}
		} else if tr.Format == "wvtt" {
			txt = extractWvttPayl(buf)
		}
		if txt != "" {
			cues = append(cues, subCue{StartMs: startMs, EndMs: endMs, Text: txt})
		}
	}

	return buildWebVTT(cues), nil
}

func extractWvttPayl(buf []byte) string {
	// Walk vttc -> payl sub-boxes
	pos := 0
	for pos+8 <= len(buf) {
		sz := int(binary.BigEndian.Uint32(buf[pos : pos+4]))
		typ := string(buf[pos+4 : pos+8])
		if sz < 8 || pos+sz > len(buf) {
			break
		}
		if typ == "vttc" {
			sub := buf[pos+8 : pos+sz]
			spos := 0
			for spos+8 <= len(sub) {
				ssz := int(binary.BigEndian.Uint32(sub[spos : spos+4]))
				styp := string(sub[spos+4 : spos+8])
				if ssz < 8 || spos+ssz > len(sub) {
					break
				}
				if styp == "payl" {
					return strings.TrimSpace(string(sub[spos+8 : spos+ssz]))
				}
				spos += ssz
			}
		} else if typ == "payl" {
			return strings.TrimSpace(string(buf[pos+8 : pos+sz]))
		}
		pos += sz
	}
	return ""
}

func appendEmbeddedSubtitleTracks(tracks []SubtitleTrack, r *http.Request, fs webdav.FileSystem, videoCleanPath string) []SubtitleTrack {
	if !isEmbeddedSubtitleContainer(videoCleanPath) {
		return tracks
	}
	f, err := fs.OpenFile(r.Context(), videoCleanPath, os.O_RDONLY, 0)
	if err != nil {
		return tracks
	}
	defer f.Close()

	embedded := probeEmbeddedSubtitles(f, videoCleanPath)
	if len(embedded) == 0 {
		return tracks
	}

	videoPathEscaped := (&url.URL{Path: path.Clean("/" + videoCleanPath)}).EscapedPath()
	for i, emb := range embedded {
		lang, label := formatEmbeddedTrackLabel(emb, i+1)
		tracks = append(tracks, SubtitleTrack{
			Title: fmt.Sprintf("%s (%s)", label, emb.Codec),
			URL:   fmt.Sprintf("%s?action=embedded_vtt&track=%d", videoPathEscaped, emb.TrackID),
			Lang:  lang,
			Label: label,
		})
	}
	return tracks
}
