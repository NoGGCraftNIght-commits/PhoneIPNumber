package main

import (
	"net"
	"strconv"

	"github.com/pion/turn/v4"
)

func itoa(i int) string { return strconv.Itoa(i) }

// startTURN relays the (still DTLS-SRTP encrypted) call media for phones that cannot reach
// each other directly, e.g. when the server node is shared to other Tailscale users.
// listen is where clients connect (0.0.0.0 with LAN access); ip is the relay address.
func startTURN(listen, ip string, port int, secret string) (*turn.Server, error) {
	pc, err := net.ListenPacket("udp4", net.JoinHostPort(listen, itoa(port)))
	if err != nil {
		return nil, err
	}
	return turn.NewServer(turn.ServerConfig{
		Realm:       "phoneipnumber",
		AuthHandler: turn.LongTermTURNRESTAuthHandler(secret, nil),
		PacketConnConfigs: []turn.PacketConnConfig{{
			PacketConn: pc,
			// Peers may only be other relay allocations on this server. Without this, any logged-in
			// user could use TURN to send UDP to localhost or the server's LAN.
			PermissionHandler: func(_ net.Addr, peer net.IP) bool { return peer.Equal(net.ParseIP(ip)) },
			RelayAddressGenerator: &turn.RelayAddressGeneratorPortRange{
				RelayAddress: net.ParseIP(ip),
				Address:      ip,
				MinPort:      49160,
				MaxPort:      49200,
			},
		}},
	})
}
