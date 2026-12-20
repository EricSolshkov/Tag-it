"""Check the multipart payload emitted by the Android upload code, entirely offline."""
from email.parser import BytesParser
from email.policy import default
from pathlib import Path
from uuid import UUID
import sys
msg = BytesParser(policy=default).parsebytes(Path(sys.argv[1]).read_bytes())
parts = {part.get_param("name", header="content-disposition"): part for part in msg.iter_parts()}
assert set(parts) == {"note", "image", "id"}
assert parts["image"].get_content_type() == "image/png"
assert parts["image"].get_payload(decode=True) == bytes([0,1,2,13,10,97,98,99,255])
assert parts["note"].get_payload(decode=True).decode("utf-8") == "温暖的光\n细腻的线 💙"
assert UUID(parts["id"].get_content()).version == 4
print("Multipart fields, UUID, UTF-8 text and image bytes verified")
