use serde::Deserialize;
use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::slice;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Mutex, OnceLock};

const MAX_REQUEST_BYTES: usize = 1024 * 1024;
const ABI_VERSION: u32 = 0x0001_0000;

#[repr(u32)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DxStatus {
    Ok = 0,
    InvalidArgument = 1,
    InvalidRequest = 2,
    UnsupportedOperation = 3,
    NotFound = 4,
    Internal = 5,
}

#[repr(u32)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DxJobState {
    Queued = 1,
    Running = 2,
    Committing = 3,
    Succeeded = 4,
    Failed = 5,
    Cancelled = 6,
    Interrupted = 7,
}

#[repr(C)]
#[derive(Clone, Copy, Debug, Default)]
pub struct DxJobEvent {
    pub struct_size: u32,
    pub state: u32,
    pub error_code: u32,
    pub progress_milli: u32,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct JobRequest {
    schema_version: u32,
    operation: String,
    #[serde(default)]
    source: Option<String>,
    #[serde(default)]
    destination: Option<String>,
    budget: JobBudget,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct JobBudget {
    max_output_bytes: u64,
    max_duration_ms: u64,
}

#[derive(Clone, Copy)]
struct Job {
    state: DxJobState,
    error_code: u32,
}

static NEXT_HANDLE: AtomicU64 = AtomicU64::new(1);
static JOBS: OnceLock<Mutex<HashMap<u64, Job>>> = OnceLock::new();

fn jobs() -> &'static Mutex<HashMap<u64, Job>> {
    JOBS.get_or_init(|| Mutex::new(HashMap::new()))
}

fn validate_request(bytes: &[u8]) -> Result<JobRequest, DxStatus> {
    if bytes.is_empty() || bytes.len() > MAX_REQUEST_BYTES {
        return Err(DxStatus::InvalidArgument);
    }
    let request: JobRequest =
        serde_json::from_slice(bytes).map_err(|_| DxStatus::InvalidRequest)?;
    if request.schema_version != 1
        || request.budget.max_output_bytes == 0
        || request.budget.max_duration_ms == 0
        || request.source.as_deref().is_some_and(str::is_empty)
        || request.destination.as_deref().is_some_and(str::is_empty)
    {
        return Err(DxStatus::InvalidRequest);
    }
    const IMPLEMENTED: &[&str] = &[
        "PROBE",
        "STREAM_COPY_TRIM",
        "EXTRACT_SUBTITLES",
        "CONCATENATE",
        "EXTRACT_AUDIO_WAV",
        "EXTRACT_AUDIO_PCM_S16LE",
        "ENCODE_PCM_M4A",
        "CREATE_EDITING_PROXY",
        "NORMALIZE_FRAME_RATE",
    ];
    if !IMPLEMENTED.contains(&request.operation.as_str()) {
        return Err(DxStatus::UnsupportedOperation);
    }
    if request.operation != "PROBE" && (request.source.is_none() || request.destination.is_none()) {
        return Err(DxStatus::InvalidRequest);
    }
    Ok(request)
}

fn create_job(bytes: &[u8]) -> Result<u64, DxStatus> {
    let request = validate_request(bytes)?;
    let _validated_operation = request.operation;
    let handle = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
    if handle == 0 {
        return Err(DxStatus::Internal);
    }
    jobs().lock().map_err(|_| DxStatus::Internal)?.insert(
        handle,
        Job {
            state: DxJobState::Queued,
            error_code: 0,
        },
    );
    Ok(handle)
}

#[no_mangle]
pub extern "C" fn dx_runtime_abi_version() -> u32 {
    ABI_VERSION
}

/// Creates a job from a bounded UTF-8 JSON request.
///
/// # Safety
/// `request` must point to `request_len` readable bytes for the duration of
/// this call, and `out_handle` must point to writable storage for one u64.
#[no_mangle]
pub unsafe extern "C" fn dx_job_create(
    request: *const u8,
    request_len: usize,
    out_handle: *mut u64,
) -> u32 {
    if request.is_null()
        || out_handle.is_null()
        || request_len == 0
        || request_len > MAX_REQUEST_BYTES
    {
        return DxStatus::InvalidArgument as u32;
    }
    catch_unwind(AssertUnwindSafe(|| {
        let bytes = unsafe { slice::from_raw_parts(request, request_len) };
        match create_job(bytes) {
            Ok(handle) => {
                unsafe { out_handle.write(handle) };
                DxStatus::Ok as u32
            }
            Err(status) => status as u32,
        }
    }))
    .unwrap_or(DxStatus::Internal as u32)
}

/// Copies the current job event into caller-owned storage.
///
/// # Safety
/// `out_event` must point to writable, properly aligned storage for one
/// `DxJobEvent` for the duration of this call.
#[no_mangle]
pub unsafe extern "C" fn dx_job_poll(handle: u64, out_event: *mut DxJobEvent) -> u32 {
    if handle == 0 || out_event.is_null() {
        return DxStatus::InvalidArgument as u32;
    }
    catch_unwind(AssertUnwindSafe(|| {
        let registry = match jobs().lock() {
            Ok(value) => value,
            Err(_) => return DxStatus::Internal as u32,
        };
        let Some(job) = registry.get(&handle) else {
            return DxStatus::NotFound as u32;
        };
        unsafe {
            out_event.write(DxJobEvent {
                struct_size: std::mem::size_of::<DxJobEvent>() as u32,
                state: job.state as u32,
                error_code: job.error_code,
                progress_milli: 0,
            });
        }
        DxStatus::Ok as u32
    }))
    .unwrap_or(DxStatus::Internal as u32)
}

#[no_mangle]
pub extern "C" fn dx_job_cancel(handle: u64) -> u32 {
    if handle == 0 {
        return DxStatus::InvalidArgument as u32;
    }
    catch_unwind(AssertUnwindSafe(|| {
        let mut registry = match jobs().lock() {
            Ok(value) => value,
            Err(_) => return DxStatus::Internal as u32,
        };
        let Some(job) = registry.get_mut(&handle) else {
            return DxStatus::NotFound as u32;
        };
        if matches!(job.state, DxJobState::Queued | DxJobState::Running) {
            job.state = DxJobState::Cancelled;
        }
        DxStatus::Ok as u32
    }))
    .unwrap_or(DxStatus::Internal as u32)
}

#[no_mangle]
pub extern "C" fn dx_job_release(handle: u64) -> u32 {
    if handle == 0 {
        return DxStatus::InvalidArgument as u32;
    }
    catch_unwind(AssertUnwindSafe(|| {
        let mut registry = match jobs().lock() {
            Ok(value) => value,
            Err(_) => return DxStatus::Internal as u32,
        };
        if registry.remove(&handle).is_some() {
            DxStatus::Ok as u32
        } else {
            DxStatus::NotFound as u32
        }
    }))
    .unwrap_or(DxStatus::Internal as u32)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn request(operation: &str) -> Vec<u8> {
        format!(
            r#"{{"schema_version":1,"operation":"{operation}","source":"file:///in","destination":"file:///out","budget":{{"max_output_bytes":100000,"max_duration_ms":60000}}}}"#
        ).into_bytes()
    }

    #[test]
    fn validates_existing_native_operation() {
        assert!(validate_request(&request("STREAM_COPY_TRIM")).is_ok());
    }

    #[test]
    fn rejects_unimplemented_phase_three_operations() {
        for operation in [
            "REVERSE_CLIP",
            "BURN_SUBTITLES",
            "NORMALIZE_LOUDNESS",
            "ENCODE_IMAGE_SEQUENCE",
        ] {
            assert_eq!(
                validate_request(&request(operation)).err(),
                Some(DxStatus::UnsupportedOperation)
            );
        }
    }

    #[test]
    fn rejects_zero_budgets_and_unknown_schema() {
        let zero = br#"{"schema_version":1,"operation":"PROBE","budget":{"max_output_bytes":0,"max_duration_ms":1}}"#;
        let future = br#"{"schema_version":2,"operation":"PROBE","budget":{"max_output_bytes":1,"max_duration_ms":1}}"#;
        assert_eq!(validate_request(zero).err(), Some(DxStatus::InvalidRequest));
        assert_eq!(
            validate_request(future).err(),
            Some(DxStatus::InvalidRequest)
        );
    }

    #[test]
    fn opaque_handle_lifecycle_is_deterministic() {
        let handle = create_job(&request("PROBE")).expect("valid request");
        assert_eq!(dx_job_cancel(handle), DxStatus::Ok as u32);
        let mut event = DxJobEvent::default();
        assert_eq!(
            unsafe { dx_job_poll(handle, &mut event) },
            DxStatus::Ok as u32
        );
        assert_eq!(event.state, DxJobState::Cancelled as u32);
        assert_eq!(dx_job_release(handle), DxStatus::Ok as u32);
        assert_eq!(
            unsafe { dx_job_poll(handle, &mut event) },
            DxStatus::NotFound as u32
        );
    }
}
