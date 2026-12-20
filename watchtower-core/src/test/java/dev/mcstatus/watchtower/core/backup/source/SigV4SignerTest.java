package dev.mcstatus.watchtower.core.backup.source;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The signer against values AWS publishes.
 *
 * <p>Source 1 and 2: "Signature Calculations for the Authorization Header: Transferring Payload in a Single Chunk"
 * in the Amazon S3 API reference (AWS Signature Version 4, example access key AKIAIOSFODNN7EXAMPLE, bucket
 * examplebucket, 24 May 2013, us-east-1). Source 3 and 4: the AWS Signature Version 4 test suite
 * (aws-sig-v4-test-suite), cases get-vanilla and get-vanilla-query-order-key-case, service "service",
 * 30 Aug 2015, us-east-1.
 */
class SigV4SignerTest {

    private static final String EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    private static final String S3_KEY = "AKIAIOSFODNN7EXAMPLE";
    private static final String S3_SECRET = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY";
    private static final Instant S3_TIME = Instant.parse("2013-05-24T00:00:00Z");

    @Test
    void s3GetObjectWithRangeMatchesTheAwsExample() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("host", "examplebucket.s3.amazonaws.com");
        headers.put("range", "bytes=0-9");
        headers.put("x-amz-content-sha256", EMPTY_SHA256);
        headers.put("x-amz-date", "20130524T000000Z");
        SigV4Signer.Result r = SigV4Signer.sign("GET", URI.create("https://examplebucket.s3.amazonaws.com/test.txt"),
                headers, EMPTY_SHA256, S3_KEY, S3_SECRET, "us-east-1", "s3", S3_TIME, true);
        assertEquals("f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41", r.signature());
        assertEquals("AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request, "
                + "SignedHeaders=host;range;x-amz-content-sha256;x-amz-date, "
                + "Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41", r.authorization());
    }

    @Test
    void s3ListObjectsMatchesTheAwsExample() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("host", "examplebucket.s3.amazonaws.com");
        headers.put("x-amz-content-sha256", EMPTY_SHA256);
        headers.put("x-amz-date", "20130524T000000Z");
        SigV4Signer.Result r = SigV4Signer.sign("GET",
                URI.create("https://examplebucket.s3.amazonaws.com/?max-keys=2&prefix=J"),
                headers, EMPTY_SHA256, S3_KEY, S3_SECRET, "us-east-1", "s3", S3_TIME, true);
        assertEquals("34b48302e7b5fa45bde8084f4b7868a86f0a534bc59db6670ed5711ef69dc6f7", r.signature());
    }

    @Test
    void testSuiteGetVanilla() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("host", "example.amazonaws.com");
        headers.put("x-amz-date", "20150830T123600Z");
        SigV4Signer.Result r = SigV4Signer.sign("GET", URI.create("https://example.amazonaws.com/"),
                headers, EMPTY_SHA256, "AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY",
                "us-east-1", "service", Instant.parse("2015-08-30T12:36:00Z"), false);
        assertEquals("5fa00fa31553b73ebf1942676e86291e8372ff2a2260956d9b8aae1d763fbf31", r.signature());
    }

    @Test
    void testSuiteQueryParametersAreSortedByName() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("host", "example.amazonaws.com");
        headers.put("x-amz-date", "20150830T123600Z");
        SigV4Signer.Result r = SigV4Signer.sign("GET",
                URI.create("https://example.amazonaws.com/?Param2=value2&Param1=value1"),
                headers, EMPTY_SHA256, "AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY",
                "us-east-1", "service", Instant.parse("2015-08-30T12:36:00Z"), false);
        assertEquals("b97d918cfa904a5beff61c982a1b6f458b799221646efd99d3219ec94cdf2500", r.signature());
    }

    @Test
    void queryValuesAreEncodedTheS3Way() {
        // The slash in a prefix goes out as %2F, and a space as %20 (never +).
        assertEquals("list-type=2&prefix=world%2Fbackups%20old",
                SigV4Signer.canonicalQuery("prefix=world/backups old&list-type=2"));
        assertEquals("a=~-_.", SigV4Signer.canonicalQuery("a=~-_."));
    }
}
