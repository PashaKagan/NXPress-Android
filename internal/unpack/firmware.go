package unpack

import (
	"archive/zip"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strings"
)

// FirmwareResult tells what Firmware wrote.
type FirmwareResult struct {
	// the .dnsp and the .zip of decrypted NCA files
	Dnsp, Zip string
	Files     int
	Bytes     int64
	Notes     []string
}

type firmwareNca struct {
	name string
	open func() (io.ReadCloser, error)
	size int64
}

// Firmware turns a firmware .zip (or a folder) of encrypted NCA files into the decrypted
// forms emulators read: a .dnsp (a PFS0 of the NCA files, each with its header and its sections
// decrypted, the sections marked as not encrypted) and a .zip of the same files. An NCA that
// is already decrypted is copied as it is.
func Firmware(ctx context.Context, source string, out string, keys Keys, progress Progress) (FirmwareResult, error) {
	var result FirmwareResult
	if keys == nil || keys.GetKey("header_key") == "" {
		return result, ErrNoKeys
	}
	headerKey, err := hex.DecodeString(keys.GetKey("header_key"))
	if err != nil || len(headerKey) != 32 {
		return result, errors.New("header_key is not valid in prod.keys")
	}
	list, closer, err := firmwareFiles(source)
	if err != nil {
		return result, err
	}
	defer closer()
	if len(list) == 0 {
		return result, ErrEmpty
	}
	if err := os.MkdirAll(out, 0o755); err != nil {
		return result, err
	}
	temp, err := os.MkdirTemp(out, ".nxpress-firmware-")
	if err != nil {
		return result, err
	}
	defer os.RemoveAll(temp)

	var total int64
	for _, f := range list {
		total += f.size
	}
	total *= 3 // decrypting, the .dnsp and the .zip
	var done int64
	tell := func(n int64, name string) {
		done += n
		if progress != nil {
			progress(done, total, name)
		}
	}

	plain := make([]string, len(list))
	titles := map[uint64]bool{}
	already := 0
	for i, f := range list {
		if err := ctx.Err(); err != nil {
			return result, err
		}
		in, err := f.open()
		if err != nil {
			return result, err
		}
		target := filepath.Join(temp, fmt.Sprintf("%04d.nca", i))
		dst, err := os.Create(target)
		if err != nil {
			in.Close()
			return result, err
		}
		was, title, err := decryptNca(ctx, in, f.size, dst, headerKey, keys, func(n int64) { tell(n, f.name) })
		in.Close()
		if cerr := dst.Close(); err == nil {
			err = cerr
		}
		if err != nil {
			return result, fmt.Errorf("%s: %w", f.name, err)
		}
		if !was {
			already++
		}
		titles[title] = true
		plain[i] = target
	}
	if already > 0 {
		result.Notes = append(result.Notes, fmt.Sprintf("%d NCA files were already decrypted", already))
	}

	// the SystemUpdate meta and the version title: without them NxEmu does not take it as a firmware
	if !titles[0x0100000000000816] || !titles[0x0100000000000809] {
		result.Notes = append(result.Notes, "this does not look like a whole firmware: its SystemUpdate meta or its version title is missing")
	}

	base := strings.TrimSuffix(filepath.Base(source), filepath.Ext(source))
	if base == "" || base == "." {
		base = "Firmware"
	}
	result.Dnsp = freeName(out, base, ".dnsp")
	if err := writeDnsp(ctx, result.Dnsp, list, plain, func(n int64) { tell(n, "") }); err != nil {
		os.Remove(result.Dnsp)
		return result, err
	}
	result.Zip = freeName(out, base+" decrypted", ".zip")
	if err := writeZip(ctx, result.Zip, list, plain, func(n int64) { tell(n, "") }); err != nil {
		os.Remove(result.Zip)
		return result, err
	}
	result.Files = len(list)
	for _, f := range list {
		result.Bytes += f.size
	}
	return result, nil
}

// the NCA files of a zip or of a folder, by name; one name is taken once
func firmwareFiles(source string) ([]firmwareNca, func(), error) {
	info, err := os.Stat(source)
	if err != nil {
		return nil, func() {}, err
	}
	var list []firmwareNca
	seen := map[string]bool{}
	add := func(name string, size int64, open func() (io.ReadCloser, error)) {
		name = filepath.Base(filepath.FromSlash(name))
		lower := strings.ToLower(name)
		if !strings.HasSuffix(lower, ".nca") || strings.HasPrefix(name, ".") || seen[lower] {
			return
		}
		seen[lower] = true
		list = append(list, firmwareNca{name: name, open: open, size: size})
	}
	closer := func() {}
	if info.IsDir() {
		err = filepath.WalkDir(source, func(path string, d os.DirEntry, err error) error {
			if err != nil || d.IsDir() {
				return err
			}
			if fi, err := d.Info(); err == nil {
				add(path, fi.Size(), func() (io.ReadCloser, error) { return os.Open(path) })
			}
			return nil
		})
	} else {
		var z *zip.ReadCloser
		if z, err = zip.OpenReader(source); err != nil {
			return nil, closer, fmt.Errorf("this is not a zip file that can be read: %w", err)
		}
		closer = func() { z.Close() }
		for _, f := range z.File {
			f := f
			if f.FileInfo().IsDir() {
				continue
			}
			add(f.Name, int64(f.UncompressedSize64), func() (io.ReadCloser, error) { return f.Open() })
		}
	}
	if err != nil {
		closer()
		return nil, func() {}, err
	}
	sort.Slice(list, func(i, j int) bool { return strings.ToLower(list[i].name) < strings.ToLower(list[j].name) })
	return list, closer, nil
}

func freeName(folder, base, ext string) string {
	clean := strings.Map(func(r rune) rune {
		switch r {
		case '/', '\\', ':', '*', '?', '"', '<', '>', '|':
			return '_'
		}
		return r
	}, base)
	name := filepath.Join(folder, clean+ext)
	for n := 2; ; n++ {
		if _, err := os.Stat(name); err != nil {
			return name
		}
		name = filepath.Join(folder, fmt.Sprintf("%s (%d)%s", clean, n, ext))
	}
}

// decryptNca writes the NCA read from in, of size bytes, decrypted: its header, in the clear,
// and each AES-CTR section as plain data, marked as not encrypted. It tells whether it had to
// decrypt (false: the NCA was already in the clear and is copied as it is).
func decryptNca(ctx context.Context, in io.Reader, size int64, dst io.Writer, headerKey []byte, keys Keys, step func(int64)) (bool, uint64, error) {
	if size < 0xC00 {
		return false, 0, errors.New("not an NCA: it is too small")
	}
	enc := make([]byte, 0xC00)
	if _, err := io.ReadFull(in, enc); err != nil {
		return false, 0, err
	}
	if m := string(enc[0x200:0x204]); m == "NCA3" || m == "DNCA" {
		// already decrypted (a DNCA, or the plain NCA3 of hactool --plaintext): its header is
		// made a DNCA, the sections as they are
		raw := append([]byte(nil), enc...)
		title := binary.LittleEndian.Uint64(raw[0x210:])
		markPlain(raw)
		if _, err := dst.Write(raw); err != nil {
			return false, title, err
		}
		step(0xC00)
		_, err := copyContext(ctx, dst, in, size-0xC00, step)
		return false, title, err
	}
	h, err := readHeader(headerKey, enc)
	if err != nil {
		return false, 0, err
	}
	raw := h.raw
	title := h.titleID
	type run struct {
		start, end uint64
		upper      []byte
	}
	var runs []run
	var key []byte
	var block cipher.Block
	for i := 0; i < 4; i++ {
		entry := raw[0x240+0x10*i:]
		start := uint64(binary.LittleEndian.Uint32(entry)) * 0x200
		end := uint64(binary.LittleEndian.Uint32(entry[4:])) * 0x200
		if end <= start {
			continue
		}
		fs := raw[0x400+0x200*i : 0x400+0x200*(i+1)]
		switch fs[4] {
		case 1:
			continue // not encrypted
		case 3, 5:
		default:
			return false, title, fmt.Errorf("a section with encryption %d cannot be decrypted", fs[4])
		}
		if binary.LittleEndian.Uint16(fs[0x170:]) != 0 {
			return false, title, errors.New("a sparse section cannot be decrypted")
		}
		if block == nil {
			if key, err = sectionKey(keys, h, nil); err != nil {
				return false, title, err
			}
			if block, err = aes.NewCipher(key); err != nil {
				return false, title, err
			}
		}
		upper := make([]byte, 8)
		for j := 0; j < 8; j++ {
			upper[j] = fs[0x147-j]
		}
		if start < 0xC00 || end > uint64(size) {
			return false, title, errors.New("a section is outside the file")
		}
		runs = append(runs, run{start, end, upper})
	}
	markPlain(raw)
	sort.Slice(runs, func(i, j int) bool { return runs[i].start < runs[j].start })
	if _, err := dst.Write(raw); err != nil {
		return false, title, err
	}
	step(0xC00)
	pos := uint64(0xC00)
	for _, r := range runs {
		if r.start < pos {
			return false, title, errors.New("sections overlap")
		}
		if _, err := copyContext(ctx, dst, in, int64(r.start-pos), step); err != nil {
			return false, title, err
		}
		counter := make([]byte, 16)
		copy(counter, r.upper)
		binary.BigEndian.PutUint64(counter[8:], r.start>>4)
		stream := cipher.StreamReader{S: cipher.NewCTR(block, counter), R: io.LimitReader(in, int64(r.end-r.start))}
		if _, err := copyContext(ctx, dst, stream, int64(r.end-r.start), step); err != nil {
			return false, title, err
		}
		pos = r.end
	}
	_, err = copyContext(ctx, dst, in, size-int64(pos), step)
	return true, title, err
}

// copyContext copies exactly n bytes, telling the steps, and stops when the context is done.
func copyContext(ctx context.Context, dst io.Writer, src io.Reader, n int64, step func(int64)) (int64, error) {
	buf := make([]byte, 1<<20)
	var total int64
	for total < n {
		if err := ctx.Err(); err != nil {
			return total, err
		}
		want := int64(len(buf))
		if n-total < want {
			want = n - total
		}
		got, err := io.ReadFull(src, buf[:want])
		if got > 0 {
			if _, werr := dst.Write(buf[:got]); werr != nil {
				return total, werr
			}
			total += int64(got)
			step(int64(got))
		}
		if err != nil {
			if err == io.ErrUnexpectedEOF || err == io.EOF {
				return total, errors.New("the file is cut short")
			}
			return total, err
		}
	}
	return total, nil
}

// writeDnsp writes a PFS0 of the decrypted files.
func writeDnsp(ctx context.Context, target string, list []firmwareNca, files []string, step func(int64)) error {
	var names []byte
	offsets := make([]uint32, len(list))
	for i, f := range list {
		offsets[i] = uint32(len(names))
		names = append(names, f.name...)
		names = append(names, 0)
	}
	headerSize := 16 + 24*len(list) + len(names)
	for headerSize%0x20 != 0 {
		names = append(names, 0)
		headerSize++
	}
	header := make([]byte, 16, headerSize)
	copy(header, "PFS0")
	le := binary.LittleEndian
	le.PutUint32(header[4:], uint32(len(list)))
	le.PutUint32(header[8:], uint32(len(names)))
	var offset uint64
	for i, f := range list {
		entry := make([]byte, 24)
		le.PutUint64(entry, offset)
		le.PutUint64(entry[8:], uint64(f.size))
		le.PutUint32(entry[16:], offsets[i])
		header = append(header, entry...)
		offset += uint64(f.size)
	}
	header = append(header, names...)
	w, err := os.Create(target)
	if err != nil {
		return err
	}
	if _, err = w.Write(header); err == nil {
		for _, path := range files {
			if err = appendFile(ctx, w, path, step); err != nil {
				break
			}
		}
	}
	if cerr := w.Close(); err == nil {
		err = cerr
	}
	return err
}

func writeZip(ctx context.Context, target string, list []firmwareNca, files []string, step func(int64)) error {
	w, err := os.Create(target)
	if err != nil {
		return err
	}
	z := zip.NewWriter(w)
	for i, f := range list {
		var e io.Writer
		if e, err = z.CreateHeader(&zip.FileHeader{Name: f.name, Method: zip.Store}); err != nil {
			break
		}
		if err = appendFile(ctx, e, files[i], step); err != nil {
			break
		}
	}
	if cerr := z.Close(); err == nil {
		err = cerr
	}
	if cerr := w.Close(); err == nil {
		err = cerr
	}
	return err
}

func appendFile(ctx context.Context, dst io.Writer, path string, step func(int64)) error {
	r, err := os.Open(path)
	if err != nil {
		return err
	}
	defer r.Close()
	info, err := r.Stat()
	if err != nil {
		return err
	}
	_, err = copyContext(ctx, dst, r, info.Size(), step)
	return err
}

// markPlain makes the header of an NCA the one of a decrypted NCA of NxEmu: the magic DNCA, no
// encryption in any section, and the hash of each FS header made again.
func markPlain(raw []byte) {
	copy(raw[0x200:], "DNCA")
	for i := 0; i < 4; i++ {
		entry := raw[0x240+0x10*i:]
		if binary.LittleEndian.Uint32(entry) == 0 && binary.LittleEndian.Uint32(entry[4:]) == 0 {
			continue
		}
		fs := raw[0x400+0x200*i : 0x400+0x200*(i+1)]
		fs[4] = 1
		digest := sha256.Sum256(fs)
		copy(raw[0x280+0x20*i:], digest[:])
	}
}
