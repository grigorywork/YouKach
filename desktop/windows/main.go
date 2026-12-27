// YouKach portable GUI launcher. Resolve the runtime relative to this executable.
package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"syscall"
	"unsafe"
)

func failure() {
	text, _ := syscall.UTF16PtrFromString("Не удалось запустить YouKach. Извлеките из ZIP всю папку программы.")
	name, _ := syscall.UTF16PtrFromString("YouKach")
	syscall.NewLazyDLL("user32.dll").NewProc("MessageBoxW").Call(0,
		uintptr(unsafe.Pointer(text)), uintptr(unsafe.Pointer(name)), 16)
	os.Exit(1)
}

func main() {
	file, err := os.Executable()
	if err != nil {
		failure()
	}
	root := filepath.Dir(file)
	args := []string{"-Xmx512m", "-Dfile.encoding=UTF-8", "--add-modules=javafx.controls",
		"-cp", "lib/*", "ru.youkach.app.DesktopKt"}
	// User input must never be treated as JVM arguments or a shell command.
	if len(os.Args) > 1 {
		args = append(args, os.Args[1])
	}
	cmd := exec.Command(filepath.Join(root, "runtime", "bin", "javaw.exe"), args...)
	cmd.Dir = root
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	if cmd.Run() != nil {
		failure()
	}
}
