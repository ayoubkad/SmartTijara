import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.annotation.JsonNaming;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.UUID;
import java.util.Map;

public class test_serialize {
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record IngestRequest(
            UUID sellerId,
            String productId,
            String content,
            Map<String, Object> metadata
    ) {}

    public static void main(String[] args) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        IngestRequest req = new IngestRequest(
            UUID.randomUUID(), "123", "content content content", Map.of()
        );
        System.out.println("Default Mapper: " + mapper.writeValueAsString(req));
    }
}
