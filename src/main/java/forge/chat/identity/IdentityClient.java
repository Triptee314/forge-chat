package forge.chat.identity;

import forge.identity.v1.IdentityServiceGrpc;
import forge.identity.v1.IdentityServiceOuterClass;
import forge.identity.v1.IdentityServiceOuterClass.ListMemberSummariesResponse;
import forge.identity.v1.IdentityServiceOuterClass.SigningKey;
import forge.identity.v1.MemberOuterClass;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class IdentityClient {
    private final IdentityServiceGrpc.IdentityServiceBlockingStub stub;

    public IdentityClient(@Value("${forge.identity-addr}") String addr) {
        ManagedChannel channel = ManagedChannelBuilder.forTarget(addr).usePlaintext().build();
        this.stub = IdentityServiceGrpc.newBlockingStub(channel);
    }

    private IdentityServiceGrpc.IdentityServiceBlockingStub withDeadline() {
        return stub.withDeadlineAfter(3, TimeUnit.SECONDS);   // never wait forever on another service
    }

    public List<SigningKey> signingKeys() {
        return withDeadline()
                .getSigningKeys(IdentityServiceOuterClass.GetSigningKeysRequest.getDefaultInstance())
                .getKeysList();
    }

    public MemberOuterClass.Member getMember(String id) {
        return withDeadline().getMember(IdentityServiceOuterClass.GetMemberRequest.newBuilder().setMemberId(id).build());
    }

    public ListMemberSummariesResponse listSummaries(String pageToken) {
        return withDeadline().listMemberSummaries(IdentityServiceOuterClass.ListMemberSummariesRequest.newBuilder()
                .setPageSize(200).setPageToken(pageToken).build());
    }
}