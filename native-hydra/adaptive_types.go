package main

import "github.com/quic-go/quic-go"

type result struct {
	Status    int
	Ms, Bytes int64
}

type profile struct {
	Name         string
	TCP, NoSNI   bool
	Version      quic.Version
	Size, Crypto uint16
	Split, Alt   int
	Family       uint8
	TimeoutMs    int
}
