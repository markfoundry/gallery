#!/usr/bin/env python3
"""Reference presigned S3 GET URLs computed with Python's hmac, independent of src/presign.mjs.
Run `python3 test/vectors.py` to print the expected URLs that test/presign.test.mjs holds. The example key is built in halves."""
import hashlib, hmac
from urllib.parse import quote

AKID = "".join(["AKIA", "IOSFODNN7", "EXAMPLE"])
SAK = "".join(["wJalrXUtnFEMI", "/K7MDENG/", "bPxRfiCYEXAMPLEKEY"])


def sign(k, msg):
    return hmac.new(k, msg.encode(), hashlib.sha256).digest()


def presign(host, path, region, amz_date, expires):
    day = amz_date[:8]
    scope = f"{day}/{region}/s3/aws4_request"
    query = "&".join([
        "X-Amz-Algorithm=AWS4-HMAC-SHA256",
        "X-Amz-Credential=" + quote(f"{AKID}/{scope}", safe=""),
        f"X-Amz-Date={amz_date}",
        f"X-Amz-Expires={expires}",
        "X-Amz-SignedHeaders=host",
    ])
    canonical = "\n".join(["GET", path, query, f"host:{host}\n", "host", "UNSIGNED-PAYLOAD"])
    to_sign = "\n".join(["AWS4-HMAC-SHA256", amz_date, scope, hashlib.sha256(canonical.encode()).hexdigest()])
    k = sign(("AWS4" + SAK).encode(), day)
    for part in (region, "s3", "aws4_request"):
        k = sign(k, part)
    return f"https://{host}{path}?{query}&X-Amz-Signature=" + hmac.new(k, to_sign.encode(), hashlib.sha256).hexdigest()


# The S3 documentation example (virtual-hosted style).
print(presign("examplebucket.s3.amazonaws.com", "/test.txt", "us-east-1", "20130524T000000Z", 86400))
# Path style as B2 serves it: a dotted bucket, a prefix with a space and a non-ASCII letter, a reserved character in the prefix.
obj = "my.bucket/Mon Album!/été/o/" + "ab" * 32
print(presign("s3.us-west-004.backblazeb2.com", "/" + quote(obj, safe="/-_.~"), "us-west-004", "20261229T103000Z", 600))
