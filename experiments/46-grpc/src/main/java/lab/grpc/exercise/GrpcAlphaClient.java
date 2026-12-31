package lab.grpc.exercise;

import io.grpc.Channel;
import java.time.Duration;
import lab.grpc.model.SupplierResult;

/// Exercise, step 2: the gRPC version of `HttpAlpha`. Keep the constructor and `search` as they
/// are, the check calls them. The supplier name in the result is `alpha`.
///
/// | what happened | result |
/// |---|---|
/// | offers | `Priced`, the same offers as over HTTP |
/// | no offers | `NoOffers` |
/// | no answer within the deadline | `Timeout` |
/// | `RESOURCE_EXHAUSTED` and the marker of a refusal | `RateLimited` |
/// | anything else | `Failed` |
///
/// The marker is a `google.rpc.ErrorInfo` in the error details, with the reason `RATE_LIMITED` and
/// the domain `alpha.example`. The description of a status is for people and changes without
/// notice.
public class GrpcAlphaClient {
  public GrpcAlphaClient(Channel channel, Duration deadline) {}

  public SupplierResult search(String from, String to, String date) {
    throw new UnsupportedOperationException("not written yet");
  }
}
