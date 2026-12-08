// Command nxpress-cli is the command line without the Wails window, built for Android.
package main

import (
	"os"

	"github.com/DeLFuS77/NXPress/internal/cli"
)

func main() {
	os.Exit(cli.RunCommand(os.Args[1:], os.Stdout, os.Stderr))
}
