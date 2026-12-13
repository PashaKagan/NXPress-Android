package jobs

import (
	"context"
	"errors"
	"fmt"
	"path/filepath"

	"github.com/DeLFuS77/NXPress/internal/unpack"

	"github.com/dtrunk90/switch-library-manager-web/settings"
)

// firmwareDecrypt is the work of --firmware: a firmware .zip of encrypted NCA files made a
// decrypted .dnsp and a .zip of the decrypted files, next to it or in the folder of -o.
func firmwareDecrypt(ctx context.Context, path string, o Options, out Output) (string, string, error) {
	keys, _ := settings.SwitchKeys()
	folder := filepath.Dir(path)
	if o.Output != "" {
		var err error
		if folder, err = outputFolder(o); err != nil {
			return "", "", err
		}
	}
	progress := out.Progress(path, "Decrypting")
	result, err := unpack.Firmware(ctx, path, folder, keys, func(done, total int64, name string) {
		progress(done, total)
	})
	if err != nil {
		if errors.Is(err, unpack.ErrEmpty) {
			return "", "", Skipped("no NCA files in it: this is not a firmware")
		}
		return "", "", err
	}
	notes := []string{fmt.Sprintf("%s, %s", count(result.Files, "NCA file", "NCA files"), size(result.Bytes)),
		filepath.Base(result.Dnsp) + " and " + filepath.Base(result.Zip)}
	notes = append(notes, result.Notes...)
	return result.Dnsp, joinNotes(notes...), nil
}
