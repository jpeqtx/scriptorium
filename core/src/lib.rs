uniffi::include_scaffolding!("vwe");

/// Core version string, shown by shells to prove the FFI chain works.
pub fn core_version() -> String {
    format!("vwe-core {}", env!("CARGO_PKG_VERSION"))
}

/// Character count following the draft counting rule:
/// count Unicode scalar values, excluding CR and LF.
/// (Final counting rules remain an open spec item, Q6.)
pub fn count_chars(text: String) -> u64 {
    text.chars().filter(|c| *c != '\r' && *c != '\n').count() as u64
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn counts_japanese() {
        assert_eq!(count_chars("港の朝".to_string()), 3);
        assert_eq!(count_chars("一行目\n二行目".to_string()), 6);
    }
}
