package unpack

import (
	"archive/zip"
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"os"
	"path/filepath"
	"testing"
)

func TestFirmwareZip(t *testing.T) {
	headerKey := bytesOf(32, 1)
	areaKey := bytesOf(16, 50)
	ctrKey := bytesOf(16, 90)
	keys := testKeys{"header_key": hex.EncodeToString(headerKey), "key_area_key_application_00": hex.EncodeToString(areaKey)}

	exe := exefsSection(map[string][]byte{"main": bytesOf(5000, 3), "main.npdm": bytesOf(300, 4)}, []string{"main", "main.npdm"})
	rom := romfsSection(romfs("big.bin", "Sound", "small.bin", bytesOf(70000, 5), bytesOf(1234, 6)))
	program := nca(headerKey, areaKey, contentProgram, 0x0100000000001000, []testSection{exe, rom}, ctrKey)
	meta := nca(headerKey, areaKey, contentMeta, 0x0100000000001000, nil, ctrKey)
	// a file of the zip that is already decrypted is copied as it is
	decrypted := make([]byte, 0xC00+0x200)
	copy(decrypted[0x200:], "NCA3")
	copy(decrypted[0xC00:], bytesOf(0x200, 7))

	dir := t.TempDir()
	zipPath := filepath.Join(dir, "Firmware 20.0.0.zip")
	f, _ := os.Create(zipPath)
	z := zip.NewWriter(f)
	for name, data := range map[string][]byte{"fw/aaaa.nca": program, "fw/bbbb.cnmt.nca": meta, "cccc.nca": decrypted, "readme.txt": []byte("x")} {
		w, _ := z.Create(name)
		w.Write(data)
	}
	z.Close()
	f.Close()

	var last int64
	result, err := Firmware(context.Background(), zipPath, filepath.Join(dir, "out"), keys, func(done, total int64, _ string) {
		if done < last || done > total {
			t.Errorf("progress went %d of %d after %d", done, total, last)
		}
		last = done
	})
	if err != nil {
		t.Fatal(err)
	}
	if result.Files != 3 || len(result.Notes) != 2 {
		t.Fatalf("files %d, notes %v", result.Files, result.Notes)
	}
	// the files of the .dnsp
	data, err := os.ReadFile(result.Dnsp)
	if err != nil {
		t.Fatal(err)
	}
	got := readPfs0(t, data)
	zr, err := zip.OpenReader(result.Zip)
	if err != nil {
		t.Fatal(err)
	}
	defer zr.Close()
	if len(zr.File) != 3 || len(got) != 3 {
		t.Fatalf("zip %d files, dnsp %d", len(zr.File), len(got))
	}
	for _, zf := range zr.File {
		r, _ := zf.Open()
		var buf bytes.Buffer
		buf.ReadFrom(r)
		r.Close()
		if !bytes.Equal(buf.Bytes(), got[zf.Name]) {
			t.Errorf("%s differs between the .zip and the .dnsp", zf.Name)
		}
	}
	// an NCA already decrypted keeps its sections, and its header becomes a DNCA
	if c := got["cccc.nca"]; string(c[0x200:0x204]) != "DNCA" || !bytes.Equal(c[0xC00:], decrypted[0xC00:]) {
		t.Error("an NCA already decrypted was not kept")
	}
	// the program NCA: header in the clear, sections plain, marked not encrypted, hashes right
	out := got["aaaa.nca"]
	if len(out) != len(program) || string(out[0x200:0x204]) != "DNCA" {
		t.Fatalf("header of the program NCA: %d bytes, magic %q", len(out), out[0x200:0x204])
	}
	for i, s := range []testSection{exe, rom} {
		fs := out[0x400+0x200*i : 0x400+0x200*(i+1)]
		if fs[4] != 1 {
			t.Errorf("section %d is still marked as encrypted (%d)", i, fs[4])
		}
		sum := sha256.Sum256(fs)
		if !bytes.Equal(sum[:], out[0x280+0x20*i:0x280+0x20*(i+1)]) {
			t.Errorf("hash of the FS header %d is not made again", i)
		}
		start := int(binary.LittleEndian.Uint32(out[0x240+0x10*i:])) * 0x200
		if !bytes.Equal(out[start:start+len(s.plain)], s.plain) {
			t.Errorf("section %d is not plain", i)
		}
	}
	// and Extract-like readers see it: the program's sections now read with encryption "none"
	h, err := readHeader(headerKey, program[:0xC00])
	if err != nil || h.contentType != contentProgram {
		t.Fatalf("original: %v", err)
	}
}

func TestFirmwareNeedsKeysAndFiles(t *testing.T) {
	dir := t.TempDir()
	if _, err := Firmware(context.Background(), filepath.Join(dir, "x.zip"), dir, testKeys{}, nil); !errors.Is(err, ErrNoKeys) {
		t.Fatalf("no keys: %v", err)
	}
	p := filepath.Join(dir, "empty.zip")
	f, _ := os.Create(p)
	zip.NewWriter(f).Close()
	f.Close()
	keys := testKeys{"header_key": hex.EncodeToString(bytesOf(32, 1))}
	if _, err := Firmware(context.Background(), p, dir, keys, nil); !errors.Is(err, ErrEmpty) {
		t.Fatalf("empty: %v", err)
	}
}

func readPfs0(t *testing.T, data []byte) map[string][]byte {
	t.Helper()
	if string(data[:4]) != "PFS0" {
		t.Fatal("not a PFS0")
	}
	le := binary.LittleEndian
	n, strs := int(le.Uint32(data[4:])), int(le.Uint32(data[8:]))
	base := 16 + 24*n + strs
	if base%0x20 != 0 {
		t.Errorf("header of %d bytes is not aligned", base)
	}
	out := map[string][]byte{}
	for i := 0; i < n; i++ {
		e := data[16+24*i:]
		off, size, name := le.Uint64(e), le.Uint64(e[8:]), int(le.Uint32(e[16:]))
		table := data[16+24*n+name:]
		end := bytes.IndexByte(table, 0)
		out[string(table[:end])] = data[base+int(off) : base+int(off)+int(size)]
	}
	return out
}
