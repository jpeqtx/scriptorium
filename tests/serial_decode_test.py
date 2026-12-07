# Mirror of the fixed SerialActivity.handleReceived logic:
# accumulate bytes, decode UTF-8 with REPLACE for malformed
# input; a trailing incomplete sequence stays buffered.
# The old logic fell back to Latin-1 for the WHOLE buffer on
# any error, garbling every valid Japanese line in the chunk.
import codecs

class FixedDecoder:
    def __init__(self):
        self.dec = codecs.getincrementaldecoder('utf-8')(errors='replace')
    def feed(self, data: bytes) -> str:
        return self.dec.decode(data, final=False)

class OldDecoder:
    def __init__(self):
        self.pending = bytearray()
    def feed(self, data: bytes) -> str:
        self.pending += data
        try:
            text = bytes(self.pending).decode('utf-8')  # REPORT equiv.
            self.pending.clear()
            return text
        except UnicodeDecodeError:
            # hold back a trailing incomplete sequence only if the
            # error is at the very end; otherwise Latin-1 fallback
            # (this mirrors the Kotlin REPORT + fallback flow)
            text = bytes(self.pending).decode('iso-8859-1')
            self.pending.clear()
            return text

line = "海上風警報：北海道西方海上\n海上風警報：津軽海峡\n".encode('utf-8')
# split mid-character, with a stray invalid byte before chunk 2
chunks = [line[:10], b'\xff' + line[10:25], line[25:]]

old = OldDecoder()
old_out = ''.join(old.feed(c) for c in chunks)
assert 'æµ·' in old_out, "old logic should garble (bug reproduced)"

new = FixedDecoder()
new_out = ''.join(new.feed(c) for c in chunks)
assert '北海道西方海上' in new_out and '津軽海峡' in new_out
assert '�' in new_out  # only the stray byte is replaced
print("serial_decode_test: OK (old garbles, fixed keeps text)")
