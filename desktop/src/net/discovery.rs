//! Finds phones announcing the report server over mDNS.
//!
//! The phone registers `_shopyoo._tcp.local` while its "Hubungkan desktop"
//! screen is open; the desktop browses that type so the user only has to
//! press Scan.

use std::collections::HashSet;
use std::time::{Duration, Instant};

use mdns_sd::{ResolvedService, ServiceDaemon, ServiceEvent};

use crate::model::DeviceInfo;

/// Service type registered by the phone.
pub const SERVICE_TYPE: &str = "_shopyoo._tcp.local.";

/// How long one scan keeps listening before returning what it found.
pub const SCAN_WINDOW: Duration = Duration::from_secs(3);

/// Failure that the UI can show without exposing internals.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DiscoveryError {
    /// The mDNS daemon could not be started or browsed.
    Unavailable(String),
}

impl std::fmt::Display for DiscoveryError {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Unavailable(reason) => write!(formatter, "Pencarian HP gagal: {reason}"),
        }
    }
}

impl std::error::Error for DiscoveryError {}

/// Turns one resolved mDNS service into a device row.
///
/// The name comes from TXT `name` when present, so the phone controls the
/// label; the id is TXT `id` or the instance name, and the host prefers an
/// IPv4 address because the report client speaks plain HTTP over the LAN.
pub fn device_from_service(service: &ResolvedService) -> Option<DeviceInfo> {
    let host = service
        .addresses
        .iter()
        .find_map(|address| match address.to_ip_addr() {
            std::net::IpAddr::V4(ipv4) => Some(ipv4.to_string()),
            std::net::IpAddr::V6(_) => None,
        })
        .unwrap_or_else(|| service.host.trim_end_matches('.').to_string());
    if host.is_empty() || service.port == 0 {
        return None;
    }
    let instance = mdns_sd::instance_name_unescaped(&service.fullname);
    let name = service
        .txt_properties
        .get_property_val_str("name")
        .map(str::to_string)
        .unwrap_or_else(|| instance.clone());
    let id = service
        .txt_properties
        .get_property_val_str("id")
        .map(str::to_string)
        .unwrap_or(instance);
    Some(DeviceInfo {
        id,
        name,
        host,
        port: service.port,
    })
}

impl DeviceInfo {
    /// Joins duplicates found for the same phone during one scan.
    fn merge(&mut self, other: &Self) {
        if other.name.len() > self.name.len() {
            self.name = other.name.clone();
        }
        if self.host.is_empty() {
            self.host = other.host.clone();
        }
    }
}

/// Collects devices from a stream of mDNS events until the channel closes.
///
/// Kept separate from the socket so tests can drive it with synthetic
/// events, and so a duplicate announcement updates instead of appending.
pub fn collect_devices(events: impl Iterator<Item = ServiceEvent>) -> Vec<DeviceInfo> {
    let mut devices: Vec<DeviceInfo> = Vec::new();
    let mut by_id: std::collections::HashMap<String, usize> = std::collections::HashMap::new();
    for event in events {
        if let ServiceEvent::ServiceResolved(service) = event {
            let Some(device) = device_from_service(&service) else {
                continue;
            };
            match by_id.get(&device.id) {
                Some(&index) => devices[index].merge(&device),
                None => {
                    by_id.insert(device.id.clone(), devices.len());
                    devices.push(device);
                }
            }
        }
    }
    devices.sort_by(|left, right| left.name.cmp(&right.name));
    devices
}

/// Browses for phones for [`SCAN_WINDOW`] and returns what answered.
///
/// Blocks the calling thread for the scan window; the UI runs it on a
/// worker thread so the window keeps repainting.
pub fn scan() -> Result<Vec<DeviceInfo>, DiscoveryError> {
    scan_with(SERVICE_TYPE, SCAN_WINDOW)
}

/// [`scan`] with an explicit service type and window, used by tests.
pub fn scan_with(service_type: &str, window: Duration) -> Result<Vec<DeviceInfo>, DiscoveryError> {
    let daemon =
        ServiceDaemon::new().map_err(|error| DiscoveryError::Unavailable(error.to_string()))?;
    let receiver = daemon
        .browse(service_type)
        .map_err(|error| DiscoveryError::Unavailable(error.to_string()))?;
    let deadline = Instant::now() + window;
    let mut events = Vec::new();
    while let Some(remaining) = deadline.checked_duration_since(Instant::now()) {
        match receiver.recv_timeout(remaining) {
            Ok(event) => {
                let stopped = matches!(event, ServiceEvent::SearchStopped(_));
                events.push(event);
                if stopped {
                    break;
                }
            }
            Err(_) => break,
        }
    }
    let _ = daemon.stop_browse(service_type);
    let _ = daemon.shutdown();
    Ok(collect_devices(events.into_iter()))
}

/// Ids already known, for the UI to mark new rows.
pub fn new_ids(previous: &HashSet<String>, found: &[DeviceInfo]) -> Vec<String> {
    found
        .iter()
        .filter(|device| !previous.contains(&device.id))
        .map(|device| device.id.clone())
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use mdns_sd::ServiceInfo;
    use std::net::Ipv4Addr;

    fn resolved(txt: &[(&str, &str)], address: Ipv4Addr, port: u16) -> Box<ResolvedService> {
        let info = ServiceInfo::new(
            SERVICE_NAME,
            "Cemilin - SM-A176B",
            "phone.local.",
            std::net::IpAddr::V4(address),
            port,
            txt,
        )
        .unwrap();
        Box::new(info.as_resolved_service())
    }

    const SERVICE_NAME: &str = "_shopyoo._tcp.local.";

    #[test]
    fn a_service_becomes_a_device_row() {
        let service = resolved(
            &[("name", "Cemilin Pempek - SM-A176B"), ("id", "phone-1")],
            Ipv4Addr::new(192, 168, 1, 10),
            8765,
        );
        assert_eq!(
            device_from_service(&service),
            Some(DeviceInfo {
                id: "phone-1".to_string(),
                name: "Cemilin Pempek - SM-A176B".to_string(),
                host: "192.168.1.10".to_string(),
                port: 8765,
            })
        );
    }

    #[test]
    fn the_instance_name_is_the_fallback_label() {
        let service = resolved(&[], Ipv4Addr::new(10, 0, 0, 5), 8765);
        let device = device_from_service(&service).unwrap();
        assert_eq!(device.name, "Cemilin - SM-A176B");
        assert_eq!(device.id, "Cemilin - SM-A176B");
        assert_eq!(device.host, "10.0.0.5");
    }

    #[test]
    fn a_duplicate_announcement_updates_one_row() {
        let first = resolved(
            &[("name", "Cemilin"), ("id", "p1")],
            Ipv4Addr::new(10, 0, 0, 5),
            8765,
        );
        let second = resolved(
            &[("name", "Cemilin Pempek - SM-A176B"), ("id", "p1")],
            Ipv4Addr::new(10, 0, 0, 5),
            8765,
        );
        let devices = collect_devices(
            [
                ServiceEvent::ServiceResolved(first),
                ServiceEvent::ServiceResolved(second),
            ]
            .into_iter(),
        );
        assert_eq!(devices.len(), 1);
        assert_eq!(devices[0].name, "Cemilin Pempek - SM-A176B");
    }

    #[test]
    fn a_scan_finds_a_registered_service() {
        let daemon = ServiceDaemon::new().unwrap();
        let info = ServiceInfo::new(
            SERVICE_NAME,
            "Cemilin - uji",
            "test-phone.local.",
            std::net::IpAddr::V4(Ipv4Addr::new(127, 0, 0, 1)),
            8765,
            [("id", "test-1")].as_slice(),
        )
        .unwrap();
        daemon.register(info).unwrap();
        let devices = scan_with(SERVICE_NAME, Duration::from_secs(5)).unwrap();
        let _ = daemon.shutdown();
        assert!(
            devices.iter().any(|device| device.id == "test-1"),
            "tidak menemukan service uji: {devices:?}"
        );
    }

    #[test]
    fn new_ids_only_lists_unseen_devices() {
        let previous: HashSet<String> = ["old".to_string()].into_iter().collect();
        let found = vec![
            DeviceInfo {
                id: "old".to_string(),
                name: "A".to_string(),
                host: "10.0.0.1".to_string(),
                port: 8765,
            },
            DeviceInfo {
                id: "new".to_string(),
                name: "B".to_string(),
                host: "10.0.0.2".to_string(),
                port: 8765,
            },
        ];
        assert_eq!(new_ids(&previous, &found), vec!["new".to_string()]);
    }
}
