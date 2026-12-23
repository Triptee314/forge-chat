package forge.chat.identity;

import forge.chat.ApiException;
import forge.tracker.v1.TrackerServiceGrpc;
import forge.tracker.v1.TrackerServiceOuterClass;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class TrackerClient {
    private final ManagedChannel channel;

    public TrackerClient(@Value("${forge.tracker-addr}") String addr) {
        this.channel = ManagedChannelBuilder.forTarget(addr).usePlaintext().build();
    }

    /** Tracker is the authority: it says whether the task exists and whether THIS user may see it. */
    public void requireTask(String userToken, String taskKey) {
        Metadata headers = new Metadata();
        headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer " + userToken);
        var stub = TrackerServiceGrpc.newBlockingStub(channel)
                .withDeadlineAfter(4, TimeUnit.SECONDS)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
        try {
            stub.getTask(TrackerServiceOuterClass.GetTaskRequest.newBuilder().setTaskKey(taskKey).build());
        } catch (StatusRuntimeException e) {
            switch (e.getStatus().getCode()) {
                case NOT_FOUND, PERMISSION_DENIED -> throw new ApiException(404, "Task not found");
                case UNAUTHENTICATED -> throw new ApiException(401, "Sign in required");
                case INVALID_ARGUMENT -> throw new ApiException(400, "Invalid task key");
                default -> throw new ApiException(503, "Tracker is not available, so this thread cannot be opened right now");
            }
        }
    }
}