//go:build windows

package main

import (
	"golang.org/x/sys/windows"
	"os"
)

func lockHistory(path string) (func(), error) {
	f, e := os.OpenFile(path+".lock", os.O_CREATE|os.O_RDWR, 0600)
	if e != nil {
		return nil, e
	}
	var ov windows.Overlapped
	h := windows.Handle(f.Fd())
	if e = windows.LockFileEx(h, windows.LOCKFILE_EXCLUSIVE_LOCK, 0, 1, 0, &ov); e != nil {
		f.Close()
		return nil, e
	}
	return func() { _ = windows.UnlockFileEx(h, 0, 1, 0, &ov); _ = f.Close() }, nil
}
