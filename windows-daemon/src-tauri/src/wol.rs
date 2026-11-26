use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4};
use socket2::{Domain, Protocol, Socket, Type};
use tokio::net::UdpSocket;
use crate::protocol::{BROADCAST_ADDRESS, PORT_WOL_UDP};

/// Parses a MAC address string ("AA:BB:CC:DD:EE:FF" or "AA-BB-CC-DD-EE-FF") into 6 bytes.
pub fn parse_mac(mac_str: &str) -> Result<[u8; 6], String> {
    let cleaned: String = mac_str
        .chars()
        .filter(|c| c.is_ascii_hexdigit())
        .collect();

    if cleaned.len() != 12 {
        return Err(format!("Invalid MAC address format: '{}'", mac_str));
    }

    let mut mac = [0u8; 6];
    for i in 0..6 {
        let byte_str = &cleaned[i * 2..i * 2 + 2];
        mac[i] = u8::from_str_radix(byte_str, 16)
            .map_err(|e| format!("Failed to parse MAC byte '{}': {}", byte_str, e))?;
    }
    Ok(mac)
}

/// Builds the 102-byte Wake-on-LAN Magic Packet: 6x 0xFF followed by 16x MAC bytes.
pub fn build_magic_packet(mac: [u8; 6]) -> [u8; 102] {
    let mut packet = [0u8; 102];
    for byte in packet.iter_mut().take(6) {
        *byte = 0xFF;
    }
    for i in 0..16 {
        let offset = 6 + i * 6;
        packet[offset..offset + 6].copy_from_slice(&mac);
    }
    packet
}

/// Sends a Wake-on-LAN Magic Packet via UDP broadcast to 255.255.255.255:9.
pub async fn send_wol(mac_str: &str) -> Result<(), String> {
    let mac = parse_mac(mac_str)?;
    let packet = build_magic_packet(mac);

    let socket = Socket::new(Domain::IPV4, Type::DGRAM, Some(Protocol::UDP))
        .map_err(|e| format!("Failed to create WoL socket: {}", e))?;
    socket
        .set_broadcast(true)
        .map_err(|e| format!("Failed to enable broadcast on WoL socket: {}", e))?;
    socket
        .set_nonblocking(true)
        .map_err(|e| format!("Failed to set nonblocking on WoL socket: {}", e))?;

    let bind_addr = SocketAddr::V4(SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, 0));
    socket
        .bind(&bind_addr.into())
        .map_err(|e| format!("Failed to bind WoL socket: {}", e))?;

    let std_socket: std::net::UdpSocket = socket.into();
    let udp = UdpSocket::from_std(std_socket)
        .map_err(|e| format!("Failed to convert WoL socket to tokio UdpSocket: {}", e))?;

    let target: SocketAddr = format!("{}:{}", BROADCAST_ADDRESS, PORT_WOL_UDP)
        .parse()
        .map_err(|e| format!("Invalid WoL target address: {}", e))?;

    udp.send_to(&packet, target)
        .await
        .map_err(|e| format!("Failed to send WoL packet: {}", e))?;

    tracing::info!(mac = mac_str, "Sent Wake-on-LAN magic packet to {}", target);
    Ok(())
}
