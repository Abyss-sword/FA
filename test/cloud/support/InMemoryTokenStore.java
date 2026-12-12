package cloud.support;

import application.cloud.CloudTokenStore;
import application.cloud.CloudTokens;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** 测试用内存令牌存储；统计调用次数并支持注入失败。 */
public final class InMemoryTokenStore implements CloudTokenStore {

    private final Map<String, CloudTokens> tokens = new ConcurrentHashMap<>();
    private final AtomicInteger saves = new AtomicInteger();
    private final AtomicInteger loads = new AtomicInteger();
    private final AtomicInteger deletes = new AtomicInteger();
    private volatile boolean available = true;
    private volatile RuntimeException saveFailure;
    private volatile RuntimeException loadFailure;
    private volatile RuntimeException deleteFailure;

    @Override
    public boolean available() {
        return available;
    }

    public void setAvailable(boolean available) {
        this.available = available;
    }

    public void setSaveFailure(RuntimeException failure) {
        this.saveFailure = failure;
    }

    public void setLoadFailure(RuntimeException failure) {
        this.loadFailure = failure;
    }

    public void setDeleteFailure(RuntimeException failure) {
        this.deleteFailure = failure;
    }

    @Override
    public String adapterName() {
        return "test-memory";
    }

    @Override
    public void save(String accountKey, CloudTokens value) {
        saves.incrementAndGet();
        if (saveFailure != null) {
            throw saveFailure;
        }
        tokens.put(accountKey, value);
    }

    @Override
    public Optional<CloudTokens> load(String accountKey) {
        loads.incrementAndGet();
        if (loadFailure != null) {
            throw loadFailure;
        }
        return Optional.ofNullable(tokens.get(accountKey));
    }

    @Override
    public void delete(String accountKey) {
        deletes.incrementAndGet();
        if (deleteFailure != null) {
            throw deleteFailure;
        }
        tokens.remove(accountKey);
    }

    public Map<String, CloudTokens> snapshot() {
        return Map.copyOf(tokens);
    }

    public int saveCount() {
        return saves.get();
    }

    public int loadCount() {
        return loads.get();
    }

    public int deleteCount() {
        return deletes.get();
    }
}
