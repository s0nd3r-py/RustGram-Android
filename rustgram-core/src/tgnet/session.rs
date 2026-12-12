//! Per-connection MTProto session tracking mirrored from
//! `TMessagesProj/jni/tgnet/ConnectionSession.cpp`.

use rand::RngCore;

use super::defines::USE_DEBUG_SESSION;

#[derive(Debug, Clone)]
pub struct ConnectionSession {
    session_id: i64,
    next_seq_no: u32,
    min_processed_message_id: i64,
    processed_message_ids: Vec<i64>,
    messages_ids_for_confirmation: Vec<i64>,
    processed_session_changes: Vec<i64>,
}

impl ConnectionSession {
    pub fn new() -> Self {
        let mut session = Self {
            session_id: 0,
            next_seq_no: 0,
            min_processed_message_id: 0,
            processed_message_ids: Vec::new(),
            messages_ids_for_confirmation: Vec::new(),
            processed_session_changes: Vec::new(),
        };
        session.generate_new_session_id();
        session
    }

    pub fn recreate_session(&mut self) {
        self.processed_message_ids.clear();
        self.min_processed_message_id = 0;
        self.messages_ids_for_confirmation.clear();
        self.processed_session_changes.clear();
        self.next_seq_no = 0;
        self.generate_new_session_id();
    }

    pub fn generate_new_session_id(&mut self) {
        let mut buf = [0u8; 8];
        rand::thread_rng().fill_bytes(&mut buf);
        let new_id = i64::from_le_bytes(buf);
        if USE_DEBUG_SESSION {
            self.session_id = (0xabcd_0000_0000_0000u64 as i64) | (new_id & 0x0000_ffff_ffff_ffff);
        } else {
            self.session_id = new_id;
        }
    }

    pub fn set_session_id(&mut self, id: i64) {
        self.session_id = id;
    }

    pub fn get_session_id(&self) -> i64 {
        self.session_id
    }

    pub fn generate_message_seq_no(&mut self, increment: bool) -> u32 {
        let value = self.next_seq_no;
        if increment {
            self.next_seq_no += 1;
        }
        value * 2 + if increment { 1 } else { 0 }
    }

    /// Returns `0` if unprocessed, `1` if duplicate/even, `2` if older than tracked window.
    pub fn is_message_id_processed(&self, message_id: i64) -> i32 {
        if (message_id & 1) == 0 {
            return 1;
        }
        if self.min_processed_message_id != 0 && message_id < self.min_processed_message_id {
            return 2;
        }
        if self.processed_message_ids.contains(&message_id) {
            return 1;
        }
        0
    }

    pub fn add_processed_message_id(&mut self, message_id: i64) {
        if self.processed_message_ids.len() > 300 {
            self.processed_message_ids.sort_unstable();
            self.processed_message_ids.drain(0..100);
            if let Some(&first) = self.processed_message_ids.first() {
                self.min_processed_message_id = first;
            }
        }
        self.processed_message_ids.push(message_id);
    }

    pub fn has_messages_to_confirm(&self) -> bool {
        !self.messages_ids_for_confirmation.is_empty()
    }

    pub fn add_message_to_confirm(&mut self, message_id: i64) {
        if !self.messages_ids_for_confirmation.contains(&message_id) {
            self.messages_ids_for_confirmation.push(message_id);
        }
    }

    pub fn take_messages_to_confirm(&mut self) -> Vec<i64> {
        std::mem::take(&mut self.messages_ids_for_confirmation)
    }

    pub fn is_session_processed(&self, session_id: i64) -> bool {
        self.processed_session_changes.contains(&session_id)
    }

    pub fn add_processed_session(&mut self, session_id: i64) {
        self.processed_session_changes.push(session_id);
    }
}

impl Default for ConnectionSession {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(test)]
mod regression_tests {
    use super::*;

    #[test]
    fn new_session_clears_the_previous_duplicate_window() {
        let mut session = ConnectionSession::new();
        for i in 0..303 {
            session.add_processed_message_id(10_001 + i * 2);
        }
        assert_eq!(session.is_message_id_processed(101), 2);
        session.add_message_to_confirm(10_001);
        session.add_processed_session(42);
        session.generate_message_seq_no(true);

        // A clock correction/new server session may produce IDs below the
        // previous session's cutoff. They must be processed in the new session.
        session.recreate_session();
        assert_eq!(session.is_message_id_processed(101), 0);
        assert!(!session.has_messages_to_confirm());
        assert!(!session.is_session_processed(42));
        assert_eq!(session.generate_message_seq_no(true), 1);
    }
}
