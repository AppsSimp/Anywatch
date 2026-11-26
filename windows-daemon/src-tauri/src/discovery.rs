use std::collections::HashMap;
use std::net::{IpAddr, Ipv4Addr, SocketAddr, SocketAddrV4};
use std::sync::Arc;
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};
use socket2::{Domain, Protocol, Socket, Type};
use tokio::net::UdpSocket;
use tokio::sync::RwLock;

use crate::protocol::{
    BeaconType, DeviceType, DiscoveryBeacon, BEACON_INTERVAL_MS, BROADCAST_ADDRESS,
    CAPABILITY_GAME_MODE_RECEIVER, CAPABILITY_GAME_MODE_SENDER, CAPABILITY_VIDEO_HANDOFF,
    DEVICE_OFFLINE_TTL_MS, PORT_DEVICE_HTTP_WS, PORT_DISCOVERY_UDP, PROTOCOL_VERSION,
};

#[derive(Debug, Clone)]
pub struct DiscoveredDevice {
    pub beacon: DiscoveryBeacon,
    pub ip: IpAddr,
    pub last_seen: Instant,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DiscoveredDeviceDto {
    pub device_id: String,
    pub device_name: String,
    pub device_type: DeviceType,
    pub ip: String,
    pub http_port: u16,
    pub mac_address: Option<String>,
    pub capabilities: Vec<String>,
}

impl From<&DiscoveredDevice> for DiscoveredDeviceDto {
    fn from(d: &DiscoveredDevice) -> Self {
        Self {
            device_id: d.beacon.device_id.clone(),
            device_name: d.beacon.device_name.clone(),
            device_type: d.beacon.device_type,
            ip: d.ip.to_string(),
            http_port: d.beacon.http_port,
            mac_address: d.beacon.mac_address.clone(),
            capabilities: d.beacon.capabilities.clone(),
        }
    }
}

#[derive(Clone)]
pub struct DiscoveryService {
    pub devices: Arc<RwLock<HashMap<String, DiscoveredDevice>>>,
    self_device_id: String,
    self_device_name: String,
    self_mac_address: Option<String>,
    socket: Arc<UdpSocket>,
}

impl DiscoveryService {
    pub fn new(
        self_device_id: String,
        self_device_name: String,
        self_mac_address: Option<String>,
    ) -> Result<Self, String> {
        let socket = Socket::new(Domain::IPV4, Type::DGRAM, Some(Protocol::UDP))
            .map_err(|e| format!("Failed to create discovery UDP socket: {}", e))?;

        socket
            .set_reuse_address(true)
            .map_err(|e| format!("Failed to set SO_REUSEADDR: {}", e))?;
        socket
            .set_broadcast(true)
            .map_err(|e| format!("Failed to set SO_BROADCAST: {}", e))?;
        socket
            .set_nonblocking(true)
            .map_err(|e| format!("Failed to set nonblocking: {}", e))?;

        let bind_addr = SocketAddr::V4(SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, PORT_DISCOVERY_UDP));
        socket
            .bind(&bind_addr.into())
            .map_err(|e| format!("Failed to bind UDP port {}: {}", PORT_DISCOVERY_UDP, e))?;

        let std_socket: std::net::UdpSocket = socket.into();
        let tokio_socket = UdpSocket::from_std(std_socket)
            .map_err(|e| format!("Failed to wrap tokio UdpSocket: {}", e))?;

        Ok(Self {
            devices: Arc::new(RwLock::new(HashMap::new())),
            self_device_id,
            self_device_name,
            self_mac_address,
            socket: Arc::new(tokio_socket),
        })
    }

    pub fn build_beacon(&self, msg_type: BeaconType) -> DiscoveryBeacon {
        DiscoveryBeacon {
            msg_type,
            protocol_version: PROTOCOL_VERSION.to_string(),
            device_id: self.self_device_id.clone(),
            device_name: self.self_device_name.clone(),
            device_type: DeviceType::WindowsPc,
            http_port: PORT_DEVICE_HTTP_WS,
            mac_address: self.self_mac_address.clone(),
            capabilities: vec![
                CAPABILITY_VIDEO_HANDOFF.to_string(),
                CAPABILITY_GAME_MODE_RECEIVER.to_string(),
                CAPABILITY_GAME_MODE_SENDER.to_string(),
            ],
        }
    }

    fn broadcast_addr() -> SocketAddr {
        SocketAddr::V4(SocketAddrV4::new(
            BROADCAST_ADDRESS.parse().unwrap_or(Ipv4Addr::BROADCAST),
            PORT_DISCOVERY_UDP,
        ))
    }

    pub async fn send_beacon_to(&self, target: SocketAddr, msg_type: BeaconType) -> Result<(), String> {
        let beacon = self.build_beacon(msg_type);
        let bytes = serde_json::to_vec(&beacon)
            .map_err(|e| format!("Failed to serialize beacon: {}", e))?;

        self.socket
            .send_to(&bytes, target)
            .await
            .map_err(|e| format!("Failed to send UDP packet to {}: {}", target, e))?;
        Ok(())
    }

    pub async fn send_discover_broadcast(&self) -> Result<(), String> {
        self.send_beacon_to(Self::broadcast_addr(), BeaconType::Discover)
            .await
    }

    pub async fn list_devices(&self) -> Vec<DiscoveredDeviceDto> {
        let map = self.devices.read().await;
        let mut list: Vec<DiscoveredDeviceDto> = map.values().map(DiscoveredDeviceDto::from).collect();
        list.sort_by(|a, b| a.device_name.cmp(&b.device_name));
        list
    }

    pub async fn get_device(&self, device_id: &str) -> Option<DiscoveredDevice> {
        let map = self.devices.read().await;
        map.get(device_id).cloned()
    }

    pub async fn find_first_tv(&self) -> Option<DiscoveredDevice> {
        let map = self.devices.read().await;
        map.values()
            .find(|d| d.beacon.device_type == DeviceType::AndroidTv)
            .cloned()
    }

    pub fn spawn_tasks(&self) {
        // 1. Periodic BEACON broadcaster (every 3000 ms)
        let svc_tx = self.clone();
        tokio::spawn(async move {
            let mut interval = tokio::time::interval(Duration::from_millis(BEACON_INTERVAL_MS));
            loop {
                interval.tick().await;
                if let Err(e) = svc_tx
                    .send_beacon_to(Self::broadcast_addr(), BeaconType::Beacon)
                    .await
                {
                    tracing::warn!("UDP beacon send error: {}", e);
                }
            }
        });

        // 2. Incoming UDP listener (BEACON & DISCOVER)
        let svc_rx = self.clone();
        tokio::spawn(async move {
            let mut buf = [0u8; 4096];
            loop {
                match svc_rx.socket.recv_from(&mut buf).await {
                    Ok((len, src_addr)) => {
                        let slice = &buf[..len];
                        match serde_json::from_slice::<DiscoveryBeacon>(slice) {
                            Ok(beacon) => {
                                if beacon.device_id == svc_rx.self_device_id {
                                    continue;
                                }

                                match beacon.msg_type {
                                    BeaconType::Discover => {
                                        // Respond immediately to incoming DISCOVER packet
                                        let reply_addr = SocketAddr::new(src_addr.ip(), PORT_DISCOVERY_UDP);
                                        if let Err(e) = svc_rx
                                            .send_beacon_to(reply_addr, BeaconType::Beacon)
                                            .await
                                        {
                                            tracing::warn!("Failed to reply to DISCOVER from {}: {}", src_addr, e);
                                        }
                                        svc_rx.upsert_device(beacon, src_addr.ip()).await;
                                    }
                                    BeaconType::Beacon => {
                                        svc_rx.upsert_device(beacon, src_addr.ip()).await;
                                    }
                                }
                            }
                            Err(e) => {
                                tracing::debug!("Ignoring malformed discovery packet from {}: {}", src_addr, e);
                            }
                        }
                    }
                    Err(e) => {
                        tracing::error!("UDP recv_from error: {}", e);
                        tokio::time::sleep(Duration::from_millis(200)).await;
                    }
                }
            }
        });

        // 3. TTL cleanup loop (10000 ms offline TTL)
        let svc_ttl = self.clone();
        tokio::spawn(async move {
            let mut interval = tokio::time::interval(Duration::from_millis(2000));
            let ttl = Duration::from_millis(DEVICE_OFFLINE_TTL_MS);
            loop {
                interval.tick().await;
                let mut map = svc_ttl.devices.write().await;
                let before = map.len();
                map.retain(|id, dev| {
                    let alive = dev.last_seen.elapsed() <= ttl;
                    if !alive {
                        tracing::info!(device_id = %id, name = %dev.beacon.device_name, "Device expired (TTL)");
                    }
                    alive
                });
                let after = map.len();
                if before != after {
                    tracing::debug!("Cleaned up {} expired device(s)", before - after);
                }
            }
        });
    }

    async fn upsert_device(&self, beacon: DiscoveryBeacon, ip: IpAddr) {
        let mut map = self.devices.write().await;
        let is_new = !map.contains_key(&beacon.device_id);
        if is_new {
            tracing::info!(
                device_id = %beacon.device_id,
                name = %beacon.device_name,
                device_type = ?beacon.device_type,
                ip = %ip,
                "Discovered new LAN device"
            );
        }
        map.insert(
            beacon.device_id.clone(),
            DiscoveredDevice {
                beacon,
                ip,
                last_seen: Instant::now(),
            },
        );
    }
}
