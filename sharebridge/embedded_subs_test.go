package sharebridge

import (
	"bytes"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func ebmlUint(v uint64) []byte {
	if v == 0 {
		return []byte{0}
	}
	var tmp [8]byte
	binary.BigEndian.PutUint64(tmp[:], v)
	i := 0
	for i < 7 && tmp[i] == 0 {
		i++
	}
	return append([]byte{}, tmp[i:]...)
}

func ebmlSize4(n int) []byte {
	// 4-byte EBML VINT size with 0x10 prefix
	u := uint32(n) | 0x10000000
	var b [4]byte
	binary.BigEndian.PutUint32(b[:], u)
	return b[:]
}

func ebmlIDBytes(id uint32) []byte {
	return ebmlUint(uint64(id))
}

func ebmlElem(id uint32, payload []byte) []byte {
	var buf bytes.Buffer
	buf.Write(ebmlIDBytes(id))
	buf.Write(ebmlSize4(len(payload)))
	buf.Write(payload)
	return buf.Bytes()
}

func makeMKVBlockPayload(trackNum uint8, relTimeMs int16, payload []byte) []byte {
	var buf bytes.Buffer
	// Track number as 1-byte EBML VINT (0x80 | trackNum)
	buf.WriteByte(0x80 | trackNum)
	var rt [2]byte
	binary.BigEndian.PutUint16(rt[:], uint16(relTimeMs))
	buf.Write(rt[:])
	buf.WriteByte(0x00) // flags
	buf.Write(payload)
	return buf.Bytes()
}

func buildSyntheticMKV() []byte {
	ebmlHdr := ebmlElem(ebmlIDHeader, []byte{0x42, 0x86, 0x81, 0x01})

	info := ebmlElem(ebmlIDInfo, ebmlElem(ebmlIDTimestampScale, ebmlUint(1000000)))

	videoTrack := ebmlElem(ebmlIDTrackEntry, bytes.Join([][]byte{
		ebmlElem(ebmlIDTrackNumber, ebmlUint(1)),
		ebmlElem(ebmlIDTrackType, ebmlUint(1)),
		ebmlElem(ebmlIDCodecID, []byte("V_MPEG4/ISO/AVC")),
	}, nil))

	subTrackUTF8 := ebmlElem(ebmlIDTrackEntry, bytes.Join([][]byte{
		ebmlElem(ebmlIDTrackNumber, ebmlUint(2)),
		ebmlElem(ebmlIDTrackType, ebmlUint(0x11)),
		ebmlElem(ebmlIDCodecID, []byte("S_TEXT/UTF8")),
		ebmlElem(ebmlIDLanguage, []byte("eng")),
		ebmlElem(ebmlIDName, []byte("Main English")),
	}, nil))

	subTrackASS := ebmlElem(ebmlIDTrackEntry, bytes.Join([][]byte{
		ebmlElem(ebmlIDTrackNumber, ebmlUint(3)),
		ebmlElem(ebmlIDTrackType, ebmlUint(0x11)),
		ebmlElem(ebmlIDCodecID, []byte("S_TEXT/ASS")),
		ebmlElem(ebmlIDLanguage, []byte("jpn")),
		ebmlElem(ebmlIDName, []byte("Signs")),
	}, nil))

	tracks := ebmlElem(ebmlIDTracks, bytes.Join([][]byte{videoTrack, subTrackUTF8, subTrackASS}, nil))

	videoFrame := ebmlElem(ebmlIDSimpleBlock, makeMKVBlockPayload(1, 0, []byte{0xde, 0xad, 0xbe, 0xef}))
	subGroup1 := ebmlElem(ebmlIDBlockGroup, bytes.Join([][]byte{
		ebmlElem(ebmlIDBlock, makeMKVBlockPayload(2, 500, []byte("Hello MKV World"))),
		ebmlElem(ebmlIDBlockDuration, ebmlUint(2500)),
	}, nil))
	subGroupUTF8Top := ebmlElem(ebmlIDBlockGroup, bytes.Join([][]byte{
		ebmlElem(ebmlIDBlock, makeMKVBlockPayload(2, 4000, []byte(`{\an8}Top UTF8 Note`))),
		ebmlElem(ebmlIDBlockDuration, ebmlUint(1500)),
	}, nil))
	subGroup2 := ebmlElem(ebmlIDBlockGroup, bytes.Join([][]byte{
		ebmlElem(ebmlIDBlock, makeMKVBlockPayload(3, 1200, []byte(`0,0,Default,,0,0,0,,{\an8}Line One\NLine Two`))),
		ebmlElem(ebmlIDBlockDuration, ebmlUint(1500)),
	}, nil))

	cluster := ebmlElem(ebmlIDCluster, bytes.Join([][]byte{
		ebmlElem(ebmlIDClusterTime, ebmlUint(1000)),
		videoFrame,
		subGroup1,
		subGroupUTF8Top,
		subGroup2,
	}, nil))

	segment := ebmlElem(ebmlIDSegment, bytes.Join([][]byte{info, tracks, cluster}, nil))
	return append(ebmlHdr, segment...)
}

func mp4Box(typ string, payload []byte) []byte {
	var buf bytes.Buffer
	var sz [4]byte
	binary.BigEndian.PutUint32(sz[:], uint32(8+len(payload)))
	buf.Write(sz[:])
	buf.WriteString(typ)
	buf.Write(payload)
	return buf.Bytes()
}

func encodeMP4Lang(a, b, c byte) []byte {
	val := (uint16(a-0x60) << 10) | (uint16(b-0x60) << 5) | uint16(c-0x60)
	var out [2]byte
	binary.BigEndian.PutUint16(out[:], val)
	return out[:]
}

func buildSyntheticMP4() []byte {
	ftyp := mp4Box("ftyp", []byte("isom\x00\x00\x02\x00isom"))

	// Sample payloads for track 2 (tx3g: 2-byte big-endian length + UTF-8 text)
	makeTx3gSample := func(s string) []byte {
		var b bytes.Buffer
		var l [2]byte
		binary.BigEndian.PutUint16(l[:], uint16(len(s)))
		b.Write(l[:])
		b.WriteString(s)
		return b.Bytes()
	}
	s1 := makeTx3gSample("Hello MP4")
	s2 := makeTx3gSample("Second Line")

	// Dummy video trak 1
	vidMdhd := mp4Box("mdhd", make([]byte, 24))
	var vidHdlrPayload [24]byte
	copy(vidHdlrPayload[8:12], "vide")
	vidHdlr := mp4Box("hdlr", vidHdlrPayload[:])
	vidTrak := mp4Box("trak", mp4Box("mdia", append(vidMdhd, vidHdlr...)))

	// Subtitle mdhd: version 0 (12 bytes zeros + timescale 1000 + duration 5000 + lang 'eng' + 2 bytes predef)
	var mdhd bytes.Buffer
	mdhd.Write(make([]byte, 12))
	_ = binary.Write(&mdhd, binary.BigEndian, uint32(1000))
	_ = binary.Write(&mdhd, binary.BigEndian, uint32(5000))
	mdhd.Write(encodeMP4Lang('e', 'n', 'g'))
	mdhd.Write([]byte{0, 0})

	var hdlr [24]byte
	copy(hdlr[8:12], "sbtl")

	var stsd bytes.Buffer
	stsd.Write(make([]byte, 8)) // version/flags + entry_count(1)
	binary.BigEndian.PutUint32(stsd.Bytes()[4:8], 1)
	var stsdEntry [16]byte
	binary.BigEndian.PutUint32(stsdEntry[0:4], 16)
	copy(stsdEntry[4:8], "tx3g")
	stsd.Write(stsdEntry[:])

	var stts bytes.Buffer
	stts.Write(make([]byte, 8))
	binary.BigEndian.PutUint32(stts.Bytes()[4:8], 2)
	_ = binary.Write(&stts, binary.BigEndian, uint32(1))
	_ = binary.Write(&stts, binary.BigEndian, uint32(2000))
	_ = binary.Write(&stts, binary.BigEndian, uint32(1))
	_ = binary.Write(&stts, binary.BigEndian, uint32(1500))

	var stsc bytes.Buffer
	stsc.Write(make([]byte, 8))
	binary.BigEndian.PutUint32(stsc.Bytes()[4:8], 1)
	_ = binary.Write(&stsc, binary.BigEndian, uint32(1))
	_ = binary.Write(&stsc, binary.BigEndian, uint32(2))
	_ = binary.Write(&stsc, binary.BigEndian, uint32(1))

	var stsz bytes.Buffer
	stsz.Write(make([]byte, 12))
	binary.BigEndian.PutUint32(stsz.Bytes()[8:12], 2)
	_ = binary.Write(&stsz, binary.BigEndian, uint32(len(s1)))
	_ = binary.Write(&stsz, binary.BigEndian, uint32(len(s2)))

	// Build temporary stbl/moov first to compute exact mdat data offset for stco
	buildSubTrak := func(chunkOffset uint32) []byte {
		var stco bytes.Buffer
		stco.Write(make([]byte, 8))
		binary.BigEndian.PutUint32(stco.Bytes()[4:8], 1)
		_ = binary.Write(&stco, binary.BigEndian, chunkOffset)

		stbl := mp4Box("stbl", bytes.Join([][]byte{
			mp4Box("stsd", stsd.Bytes()),
			mp4Box("stts", stts.Bytes()),
			mp4Box("stsc", stsc.Bytes()),
			mp4Box("stsz", stsz.Bytes()),
			mp4Box("stco", stco.Bytes()),
		}, nil))
		minf := mp4Box("minf", stbl)
		mdia := mp4Box("mdia", bytes.Join([][]byte{
			mp4Box("mdhd", mdhd.Bytes()),
			mp4Box("hdlr", hdlr[:]),
			minf,
		}, nil))
		return mp4Box("trak", mdia)
	}

	tempMoov := mp4Box("moov", append(vidTrak, buildSubTrak(0)...))
	mdatDataOffset := uint32(len(ftyp) + len(tempMoov) + 8)
	finalMoov := mp4Box("moov", append(vidTrak, buildSubTrak(mdatDataOffset)...))
	mdat := mp4Box("mdat", append(s1, s2...))
	return bytes.Join([][]byte{ftyp, finalMoov, mdat}, nil)
}

func TestEmbeddedMKVAndMP4SubtitleExtractionAndEndpoints(t *testing.T) {
	mkvData := buildSyntheticMKV()
	mkvTracks := probeMKVSubtitles(bytes.NewReader(mkvData))
	if len(mkvTracks) != 2 {
		t.Fatalf("Expected 2 MKV subtitle tracks, got %d (%+v)", len(mkvTracks), mkvTracks)
	}
	vttUTF8, err := extractMKVSubtitleVTT(bytes.NewReader(mkvData), 2)
	if err != nil {
		t.Fatalf("extractMKVSubtitleVTT(2): %v", err)
	}
	if !strings.Contains(vttUTF8, "00:00:01.500 --> 00:00:04.000") || !strings.Contains(vttUTF8, "Hello MKV World") {
		t.Fatalf("Unexpected MKV UTF8 VTT:\n%s", vttUTF8)
	}
	if strings.Contains(vttUTF8, `\an8`) || !strings.Contains(vttUTF8, "line:8%") || !strings.Contains(vttUTF8, "Top UTF8 Note") {
		t.Fatalf("Expected MKV S_TEXT/UTF8 {\\an8} cue converted to line:8%% without raw tag, got:\n%s", vttUTF8)
	}

	vttASS, err := extractMKVSubtitleVTT(bytes.NewReader(mkvData), 3)
	if err != nil {
		t.Fatalf("extractMKVSubtitleVTT(3): %v", err)
	}
	if strings.Contains(vttASS, `\an8`) || !strings.Contains(vttASS, "line:8%") || !strings.Contains(vttASS, "Line One\nLine Two") {
		t.Fatalf("Expected ASS {\\an8} mapped to line:8%% & \\N converted to newline, got:\n%s", vttASS)
	}

	mp4Data := buildSyntheticMP4()
	mp4Tracks := probeMP4Subtitles(bytes.NewReader(mp4Data))
	if len(mp4Tracks) != 1 || mp4Tracks[0].TrackID != 2 || mp4Tracks[0].Language != "eng" {
		t.Fatalf("Unexpected MP4 tracks: %+v", mp4Tracks)
	}
	vttMP4, err := extractMP4SubtitleVTT(bytes.NewReader(mp4Data), 2)
	if err != nil {
		t.Fatalf("extractMP4SubtitleVTT(2): %v", err)
	}
	if !strings.Contains(vttMP4, "Hello MP4") || !strings.Contains(vttMP4, "00:00:02.000 --> 00:00:03.500") || !strings.Contains(vttMP4, "Second Line") {
		t.Fatalf("Unexpected MP4 VTT:\n%s", vttMP4)
	}

	// End-to-end WebDAV HTTP endpoint & UI HTML validation
	tempDir, err := os.MkdirTemp("", "embedded_subs_test_*")
	if err != nil {
		t.Fatalf("MkdirTemp: %v", err)
	}
	defer os.RemoveAll(tempDir)

	if err := os.WriteFile(filepath.Join(tempDir, "movie [1].mkv"), mkvData, 0644); err != nil {
		t.Fatalf("WriteFile mkv: %v", err)
	}
	if err := os.WriteFile(filepath.Join(tempDir, "clip.mp4"), mp4Data, 0644); err != nil {
		t.Fatalf("WriteFile mp4: %v", err)
	}

	port := 18096
	user, pass := "admin", "secret"
	if err := StartWebDAVServer(tempDir, port, user, pass, false); err != nil {
		t.Fatalf("StartWebDAVServer: %v", err)
	}
	defer StopWebDAVServer()
	time.Sleep(50 * time.Millisecond)

	client := &http.Client{Timeout: 5 * time.Second}
	baseURL := fmt.Sprintf("http://127.0.0.1:%d", port)

	// Query subtitles JSON for MKV (with spaces & brackets in filename)
	req, _ := http.NewRequest(http.MethodGet, baseURL+"/movie%20%5B1%5D.mkv?action=subtitles", nil)
	req.SetBasicAuth(user, pass)
	resp, err := client.Do(req)
	if err != nil {
		t.Fatalf("GET subtitles: %v", err)
	}
	var subList []SubtitleTrack
	if err := json.NewDecoder(resp.Body).Decode(&subList); err != nil {
		t.Fatalf("Decode subtitles JSON: %v", err)
	}
	_ = resp.Body.Close()
	if len(subList) != 2 {
		t.Fatalf("Expected 2 embedded subtitle tracks in JSON, got %d (%+v)", len(subList), subList)
	}
	if !strings.Contains(subList[0].Label, "[Embedded]") {
		t.Fatalf("Expected [Embedded] label, got %+v", subList[0])
	}

	// Fetch first extracted MKV VTT via returned URL
	reqVtt, _ := http.NewRequest(http.MethodGet, baseURL+subList[0].URL, nil)
	reqVtt.SetBasicAuth(user, pass)
	respVtt, err := client.Do(reqVtt)
	if err != nil {
		t.Fatalf("GET embedded_vtt: %v", err)
	}
	vttBytes, _ := io.ReadAll(respVtt.Body)
	_ = respVtt.Body.Close()
	if respVtt.StatusCode != http.StatusOK || !strings.Contains(respVtt.Header.Get("Content-Type"), "text/vtt") {
		t.Fatalf("Unexpected embedded_vtt response: status=%d ct=%q", respVtt.StatusCode, respVtt.Header.Get("Content-Type"))
	}
	if !strings.Contains(string(vttBytes), "Hello MKV World") {
		t.Fatalf("Expected Hello MKV World in extracted VTT, got:\n%s", string(vttBytes))
	}

	// Query & fetch MP4 embedded VTT
	reqMP4, _ := http.NewRequest(http.MethodGet, baseURL+"/clip.mp4?action=embedded_vtt&track=2", nil)
	reqMP4.SetBasicAuth(user, pass)
	respMP4, err := client.Do(reqMP4)
	if err != nil {
		t.Fatalf("GET mp4 embedded_vtt: %v", err)
	}
	mp4VttBytes, _ := io.ReadAll(respMP4.Body)
	_ = respMP4.Body.Close()
	if !strings.Contains(string(mp4VttBytes), "Hello MP4") {
		t.Fatalf("Expected Hello MP4 in MP4 VTT, got:\n%s", string(mp4VttBytes))
	}

	// Verify rendered UI HTML contains player controls, subtitle overlay & styling menu
	reqUI, _ := http.NewRequest(http.MethodGet, baseURL+"/", nil)
	reqUI.SetBasicAuth(user, pass)
	respUI, err := client.Do(reqUI)
	if err != nil {
		t.Fatalf("GET /: %v", err)
	}
	uiBytes, _ := io.ReadAll(respUI.Body)
	_ = respUI.Body.Close()
	uiStr := string(uiBytes)
	if respUI.StatusCode != http.StatusOK {
		t.Fatalf("GET / returned %d", respUI.StatusCode)
	}
	for _, want := range []string{
		"handleOpenNewTab(this)",
		".media-player-box.is-fullscreen",
		"selectSubtitleTrackObj",
		`id="subtitle-overlay"`,
		`id="sub-pos-slider"`,
		"renderActiveSubtitles",
	} {
		if !strings.Contains(uiStr, want) {
			t.Fatalf("Expected %q in WebDAV UI HTML", want)
		}
	}
	if strings.Contains(uiStr, ":-moz-full-screen") {
		t.Fatalf("Broken grouped :-moz-full-screen selector should have been removed")
	}

	// Verify standalone new-tab player route (?action=play&t=42&sub=1)
	reqPlay, _ := http.NewRequest(http.MethodGet, baseURL+"/clip.mp4?action=play&t=42&sub=1", nil)
	reqPlay.SetBasicAuth(user, pass)
	respPlay, err := client.Do(reqPlay)
	if err != nil {
		t.Fatalf("GET standalone play: %v", err)
	}
	playBytes, _ := io.ReadAll(respPlay.Body)
	_ = respPlay.Body.Close()
	playStr := string(playBytes)
	if respPlay.StatusCode != http.StatusOK {
		t.Fatalf("GET /clip.mp4?action=play returned %d", respPlay.StatusCode)
	}
	for _, want := range []string{
		`<body class="standalone-player">`,
		`data-standalone="1"`,
		`data-autoplay-time="42"`,
		`data-autoplay-sub="1"`,
		"Back to Folder",
		`id="subtitle-overlay"`,
		`id="sub-pos-slider"`,
	} {
		if !strings.Contains(playStr, want) {
			t.Fatalf("Expected %q in standalone player HTML", want)
		}
	}
}

func TestExternalSRTASSParsingAndEndpoints(t *testing.T) {
	srtInput := strings.Join([]string{
		"1",
		"00:00:01,000 --> 00:00:03,000",
		`{\an8}Top Sign`,
		"",
		"2",
		"00:00:04,000 --> 00:00:06,000",
		`{\an1}Bottom Left`,
		"",
		"3",
		"00:00:07,000 --> 00:00:09,000",
		"Normal Bottom Center",
		"",
	}, "\n")

	srtVTT, err := convertExternalSubtitleToVTT([]byte(srtInput), ".srt")
	if err != nil {
		t.Fatalf("convertExternalSubtitleToVTT(.srt): %v", err)
	}
	if strings.Contains(srtVTT, `{\an`) || !strings.Contains(srtVTT, "line:10%") || !strings.Contains(srtVTT, "Top Sign") {
		t.Fatalf("Expected SRT {\\an8} -> line:10%% without leaked tag, got:\n%s", srtVTT)
	}
	if !strings.Contains(srtVTT, "align:left line:90%") || !strings.Contains(srtVTT, "Bottom Left") {
		t.Fatalf("Expected SRT {\\an1} -> align:left line:90%%, got:\n%s", srtVTT)
	}
	// Normal cue (00:00:07.000 --> 00:00:09.000) should NOT hardcode line:90% so Bottom Offset slider controls it
	if strings.Contains(srtVTT, "00:00:07.000 --> 00:00:09.000 line:90%") {
		t.Fatalf("Normal SRT bottom-center cue should omit hardcoded line:90%%, got:\n%s", srtVTT)
	}

	assInput := strings.Join([]string{
		"[Script Info]",
		"ScriptType: v4.00+",
		"PlayResX: 1280",
		"PlayResY: 720",
		"",
		"[V4+ Styles]",
		"Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding",
		"Style: Default,Arial,36,&H00FFFFFF,&H000000FF,&H00000000,&H64000000,0,0,0,0,100,100,0,0,1,2,0,2,10,10,10,1",
		"",
		"[Events]",
		"Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text",
		`Dialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,{\an8\i1}Chapter Title{\i0}`,
		`Dialogue: 0,0:00:04.00,0:00:06.00,Default,,0,0,0,,{\pos(640,180)}Centered Quarter Top`,
		`Dialogue: 0,0:00:07.00,0:00:09.00,Default,,0,0,0,,{\p1}m 0 0 l 100 100{\p0}`,
		"",
	}, "\n")

	assVTT, err := convertExternalSubtitleToVTT([]byte(assInput), ".ass")
	if err != nil {
		t.Fatalf("convertExternalSubtitleToVTT(.ass): %v", err)
	}
	if strings.Contains(assVTT, `{\`) {
		t.Fatalf("ASS override tags leaked into VTT output:\n%s", assVTT)
	}
	if !strings.Contains(assVTT, "line:8%") || !strings.Contains(assVTT, "<i>Chapter Title</i>") {
		t.Fatalf("Expected ASS {\\an8\\i1} -> line:8%% + <i>Chapter Title</i>, got:\n%s", assVTT)
	}
	if !strings.Contains(assVTT, "line:25%") || !strings.Contains(assVTT, "position:50%,center") || !strings.Contains(assVTT, "Centered Quarter Top") {
		t.Fatalf("Expected ASS {\\pos(640,180)} -> line:25%% & position:50%%,center, got:\n%s", assVTT)
	}
	if strings.Contains(assVTT, "m 0 0 l 100 100") {
		t.Fatalf("Expected ASS vector drawing {\\p1}...{\\p0} to be suppressed, got:\n%s", assVTT)
	}

	// HTTP endpoint check for external .ass & .srt alongside video
	tempDir, err := os.MkdirTemp("", "ext_subs_test_*")
	if err != nil {
		t.Fatalf("MkdirTemp: %v", err)
	}
	defer os.RemoveAll(tempDir)

	if err := os.WriteFile(filepath.Join(tempDir, "clip.mp4"), buildSyntheticMP4(), 0644); err != nil {
		t.Fatalf("WriteFile mp4: %v", err)
	}
	if err := os.WriteFile(filepath.Join(tempDir, "clip.en.srt"), []byte(srtInput), 0644); err != nil {
		t.Fatalf("WriteFile srt: %v", err)
	}
	if err := os.WriteFile(filepath.Join(tempDir, "clip.ja.ass"), []byte(assInput), 0644); err != nil {
		t.Fatalf("WriteFile ass: %v", err)
	}

	port := 18097
	user, pass := "admin", "secret"
	if err := StartWebDAVServer(tempDir, port, user, pass, false); err != nil {
		t.Fatalf("StartWebDAVServer: %v", err)
	}
	defer StopWebDAVServer()
	time.Sleep(50 * time.Millisecond)

	client := &http.Client{Timeout: 5 * time.Second}
	baseURL := fmt.Sprintf("http://127.0.0.1:%d", port)

	req, _ := http.NewRequest(http.MethodGet, baseURL+"/clip.mp4?action=subtitles", nil)
	req.SetBasicAuth(user, pass)
	resp, err := client.Do(req)
	if err != nil {
		t.Fatalf("GET subtitles: %v", err)
	}
	var tracks []SubtitleTrack
	if err := json.NewDecoder(resp.Body).Decode(&tracks); err != nil {
		t.Fatalf("Decode subtitles JSON: %v", err)
	}
	_ = resp.Body.Close()

	var foundSRT, foundASS bool
	for _, tr := range tracks {
		if tr.Title == "clip.en.srt" && strings.HasSuffix(tr.URL, "?action=vtt") {
			foundSRT = true
		}
		if tr.Title == "clip.ja.ass" && strings.HasSuffix(tr.URL, "?action=vtt") {
			foundASS = true
		}
	}
	if !foundSRT || !foundASS {
		t.Fatalf("Expected both external .srt and .ass tracks with ?action=vtt, got %+v", tracks)
	}

	reqASS, _ := http.NewRequest(http.MethodGet, baseURL+"/clip.ja.ass?action=vtt", nil)
	reqASS.SetBasicAuth(user, pass)
	respASS, err := client.Do(reqASS)
	if err != nil {
		t.Fatalf("GET ass vtt: %v", err)
	}
	assBody, _ := io.ReadAll(respASS.Body)
	_ = respASS.Body.Close()
	if respASS.StatusCode != http.StatusOK || !strings.Contains(string(assBody), "position:50%,center") {
		t.Fatalf("Unexpected HTTP ASS->VTT response (%d):\n%s", respASS.StatusCode, string(assBody))
	}
}
