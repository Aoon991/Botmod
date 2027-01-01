package com.example.botmod.client;

import com.example.botmod.Net;
import com.google.gson.Gson;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Bảng điều khiển. Chỉ dùng nút, ô nhập và dòng chữ có sẵn của game. */
public class BotScreen extends Screen {
    private static final String[] TABS = {"Bot", "Khu vực", "Nghề", "Túi đồ", "Kho", "EXP"};
    private static BotScreen current;
    private static Net.Snapshot data = new Net.Snapshot("", List.of(), new Net.Page(List.of(), 0, 1, true, 0));
    private static int tab = 0;
    private static String selected = "";
    // giữ nội dung đã nhập khi đổi tab hoặc đóng bảng
    private static final String[] COORDS = {"", "", "", "", "", ""};
    private static String newName = "", amount = "64", blocks = "";

    private record Label(StringWidget widget, Supplier<String> text) {}
    private final List<Label> labels = new ArrayList<>();
    private final EditBox[] coordBoxes = new EditBox[6];
    private int left, ticks;
    private Button armorButton, pickupButton, expButton;
    private final List<Button> cells = new ArrayList<>();
    private static long picked = -1; // vật phẩm đang chọn trong kho
    private static String itemKey = "", query = "", takeAmount = "64";
    private static int stockPage = 0, workPage = 0, sortMode = 0;
    private static List<ItemStack> stacks = List.of();

    public BotScreen() { super(Component.literal("Bảng điều khiển bot")); }

    static void receive(String json) {
        data = new Gson().fromJson(json, Net.Snapshot.class);
        if (current != null) current.refresh();
    }

    private static void send(String line) { ClientPlayNetworking.send(new Net.Cmd(line)); }

    private static Net.Info bot() {
        for (Net.Info i : data.bots()) if (i.name().equals(selected)) return i;
        if (data.bots().isEmpty()) return null;
        selected = data.bots().get(0).name();
        return data.bots().get(0);
    }

    /** Gửi lệnh cho bot đang chọn. */
    private static void act(String command, String rest) {
        if (bot() != null) send(command + " " + selected + " " + rest);
    }

    private void cycle(int step) {
        int n = data.bots().size();
        if (n == 0) return;
        int i = 0;
        for (int k = 0; k < n; k++) if (data.bots().get(k).name().equals(selected)) i = k;
        selected = data.bots().get(Math.floorMod(i + step, n)).name();
        refresh();
        request();
    }

    private Button button(String text, int x, int y, int w, Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(text), b -> action.run()).bounds(left + x, y, w, 18).build());
    }

    private EditBox box(int x, int y, int w, String value, String hint, java.util.function.Consumer<String> save) {
        EditBox e = new EditBox(font, left + x, y, w, 18, Component.literal(hint));
        e.setMaxLength(200);
        e.setValue(value);
        e.setResponder(save);
        return addRenderableWidget(e);
    }

    private void label(int x, int y, Supplier<String> text) {
        StringWidget w = new StringWidget(Component.literal(""), font);
        w.setPosition(left + x, y);
        addRenderableWidget(w);
        labels.add(new Label(w, text));
    }

    private void text(int x, int y, String s) { label(x, y, () -> s); }

    private void field(int x, int y, java.util.function.Function<Net.Info, String> get) {
        label(x, y, () -> bot() == null ? "Chưa có bot. Hãy tạo ở tab Bot." : get.apply(bot()));
    }

    private void refresh() {
        if (expButton != null) {
            expButton.setMessage(Component.literal("Lấy EXP (cấp " + (bot() == null ? 0 : bot().xp()) + ")"));
        }
        if (armorButton != null) {
            armorButton.setMessage(Component.literal(bot() != null && bot().autoArmor() ? "Tháo giáp" : "Tự mặc giáp"));
        }
        if (pickupButton != null) {
            pickupButton.setMessage(Component.literal(data.stock().autoPickup() ? "Tự hút: BẬT" : "Tự hút: TẮT"));
        }
        for (int i = 0; i < cells.size(); i++) {
            boolean used = i < data.stock().rows().size();
            var row = used ? data.stock().rows().get(i) : null;
            // khoảng trắng đẩy số sang phải, chừa chỗ cho biểu tượng
            cells.get(i).setMessage(Component.literal(used ? "      " + shortCount(row.count()) : ""));
            cells.get(i).active = used && row.id() != picked;
        }
        for (Label l : labels) {
            String s = l.text().get();
            l.widget().setMessage(Component.literal(s));
            l.widget().setWidth(font.width(s));
        }
    }

    @Override
    protected void init() {
        current = this;
        labels.clear();
        expButton = null;
        pickupButton = null;
        cells.clear();
        armorButton = null;
        left = width / 2 - 155;
        for (int i = 0; i < TABS.length; i++) {
            int t = i;
            button(TABS[i], i * 52, 6, 50, () -> { tab = t; rebuildWidgets(); }).active = i != tab;
        }
        button("<", 0, 28, 20, () -> cycle(-1));
        button(">", 290, 28, 20, () -> cycle(1));
        label(28, 33, () -> bot() == null ? "Bot: (chưa có)" : "Bot đang chọn: " + selected);

        switch (tab) {
            case 0 -> botTab();
            case 1 -> areaTab();
            case 2 -> workTab();
            case 3 -> bagTab();
            case 4 -> chestTab();
            default -> xpTab();
        }
        label(0, height - 12, () -> data.message());
        refresh();
        request();
    }

    static void receiveItems(String key, List<ItemStack> list) {
        itemKey = key;
        stacks = list;
        if (current != null) current.refresh();
    }

    /** Hỏi server dữ liệu mới, kèm vật phẩm nếu đang ở tab Túi đồ hoặc Kho. */
    private void request() {
        String view = viewKey();
        send(view.isEmpty() ? "state" : view);
    }

    private String viewKey() {
        if (tab == 3 && bot() != null) return "view bot " + selected;
        if (tab == 4) return ("view kho " + stockPage + " " + sortMode + " " + query.trim()).trim();
        return "";
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        String view = viewKey();
        if (view.isEmpty() || !view.equals(itemKey)) return;
        if (tab == 4) {
            int mx = (int) graphics.mouseX(), my = (int) graphics.mouseY();
            for (int i = 0; i < stacks.size() && i < data.stock().rows().size(); i++) {
                int x = left + (i % 5) * 62, y = 74 + (i / 5) * 20;
                graphics.item(stacks.get(i), x + 3, y + 1);
                if (data.stock().rows().get(i).id() == picked) graphics.item(stacks.get(i), left + 3, 179);
                if (mx >= x && mx < x + 60 && my >= y && my < y + 18) {
                    graphics.setTooltipForNextFrame(font, stacks.get(i), mx, my); // tên chỉ hiện khi trỏ vào
                }
            }
            return;
        }
        int top = 66;
        int mouseX = (int) graphics.mouseX(), mouseY = (int) graphics.mouseY();
        for (int i = 0; i < stacks.size(); i++) { // rương thường 3 hàng, rương đôi 6 hàng, túi 4 hàng
            int x = left + 74 + (i % 9) * 18, y = top + (i / 9) * 18;
            graphics.fill(x, y, x + 18, y + 18, 0xFF373737);
            graphics.fill(x + 1, y + 1, x + 17, y + 17, 0xFF8B8B8B);
            ItemStack stack = stacks.get(i);
            if (stack.isEmpty()) continue;
            graphics.item(stack, x + 1, y + 1);
            graphics.itemDecorations(font, stack, x + 1, y + 1); // số lượng và thanh độ bền
            if (mouseX >= x && mouseX < x + 18 && mouseY >= y && mouseY < y + 18) {
                graphics.setTooltipForNextFrame(font, stack, mouseX, mouseY);
            }
        }
    }

    private void botTab() {
        box(0, 54, 200, newName, "Tên bot mới", v -> newName = v);
        button("Tạo bot", 206, 54, 104, () -> {
            if (newName.isBlank()) return;
            selected = newName.trim();
            send("tao " + selected);
        });
        button("Đến chỗ tôi", 0, 78, 102, () -> act("den", ""));
        button("Dừng việc", 104, 78, 102, () -> act("dung", ""));
        button("Xóa bot", 208, 78, 102, () -> act("xoa", ""));
        field(0, 104, b -> "Việc: " + b.job());
        field(0, 116, b -> "Máu: " + b.hp() + "   Đói: " + b.food() + "/20");
        field(0, 128, b -> "Vị trí: " + b.pos());
        field(0, 145, b -> "Giáp: " + b.armor() + " điểm");
        armorButton = button("Tự mặc giáp", 200, 140, 110, () -> act("giap", ""));
        for (int i = 0; i < 5; i++) {
            int k = i;
            label(0, 164 + i * 11, () -> k < data.bots().size()
                    ? data.bots().get(k).name() + ": " + data.bots().get(k).job() : "");
        }
    }

    private void areaTab() {
        String[] names = {"x1", "y1", "z1", "x2", "y2", "z2"};
        for (int corner = 0; corner < 2; corner++) {
            int y = 66 + corner * 36, c = corner;
            text(0, y - 11, "Góc " + (corner + 1) + " (x, y, z)");
            for (int i = 0; i < 3; i++) {
                int k = corner * 3 + i;
                coordBoxes[k] = box(i * 62, y, 58, COORDS[k], names[k], v -> COORDS[k] = v);
            }
            button("Lấy chỗ tôi đứng", 190, y, 120, () -> {
                BlockPos p = minecraft.player.blockPosition();
                coordBoxes[c * 3].setValue(String.valueOf(p.getX()));
                coordBoxes[c * 3 + 1].setValue(String.valueOf(p.getY()));
                coordBoxes[c * 3 + 2].setValue(String.valueOf(p.getZ()));
            });
        }
        button("Lưu khu vực cho bot", 0, 128, 310, () -> {
            for (String v : COORDS) if (!v.trim().matches("-?\\d{1,8}")) {
                data = new Net.Snapshot("Hãy điền đủ 6 số", data.bots(), data.stock());
                refresh();
                return;
            }
            act("khuvuc", String.join(" ", COORDS).trim());
        });
        field(0, 154, b -> "Khu vực hiện tại: " + b.area());
        button("Mở rộng ra trọn chunk", 0, 170, 310, this::wholeChunks);
        text(0, 194, "Để trống: lấy chunk bạn đứng. Xong bấm Lưu khu vực.");
    }

    /** Làm tròn x, z ra mép chunk; ô trống thì lấy theo chỗ người chơi đứng. */
    private void wholeChunks() {
        BlockPos p = minecraft.player.blockPosition();
        int[] def = {p.getX(), minecraft.level.getMinY(), p.getZ(), p.getX(), p.getY() + 5, p.getZ()};
        int[] v = new int[6];
        for (int i = 0; i < 6; i++) v[i] = COORDS[i].trim().matches("-?\\d{1,8}") ? Integer.parseInt(COORDS[i].trim()) : def[i];
        int x1 = Math.min(v[0], v[3]) >> 4 << 4, x2 = (Math.max(v[0], v[3]) >> 4 << 4) + 15;
        int z1 = Math.min(v[2], v[5]) >> 4 << 4, z2 = (Math.max(v[2], v[5]) >> 4 << 4) + 15;
        int[] result = {x1, v[1], z1, x2, v[4], z2};
        for (int i = 0; i < 6; i++) coordBoxes[i].setValue(String.valueOf(result[i]));
    }

    private void workTab() {
        field(0, 55, b -> "Đang làm: " + b.job());
        button("Nghỉ việc", 230, 50, 80, () -> act("dung", ""));
        String[] jobs = {"Tiều Phu", "Ngư Dân", "Nông Dân", "Thợ Mỏ"};
        for (int i = 0; i < jobs.length; i++) {
            int g = i;
            button(jobs[i], i * 78, 74, 76, () -> { workPage = g; rebuildWidgets(); }).active = i != workPage;
        }
        switch (workPage) {
            case 0 -> {
                text(0, 102, "Chặt gỗ trong khu vực và trồng lại khi có mầm.");
                text(0, 114, "Hết cây thì chờ cây mọc rồi làm tiếp.");
                button("Làm Tiều Phu", 0, 130, 310, () -> act("tieuphu", ""));
                field(0, 160, b -> "Khu vực: " + b.area());
            }
            case 1 -> {
                text(0, 102, "Đưa bot đến sát mép nước trước.");
                button("Làm Ngư Dân", 0, 130, 310, () -> act("cauca", ""));
            }
            case 2 -> {
                text(0, 102, "Đặt khu vực trùm lên lớp đất, có sẵn ô nước.");
                text(0, 114, "Kho hoặc túi cần: hạt giống, cuốc (hoặc vật liệu).");
                button("Làm Nông Dân", 0, 130, 310, () -> act("nongdan", ""));
                field(0, 160, b -> "Khu vực: " + b.area());
            }
            default -> minerTab();
        }
    }

    private void minerTab() {
        text(0, 101, "Số lượng:");
        EditBox number = box(60, 96, 60, amount, "Số lượng", v -> amount = v);
        String[] quick = {"16", "64", "256", "1000"};
        for (int i = 0; i < quick.length; i++) {
            String q = quick[i];
            button(q, 130 + i * 45, 96, 43, () -> number.setValue(q));
        }
        String[][] ores = {{"Than", "than"}, {"Sắt", "sat"}, {"Đồng", "dong"}, {"Vàng", "vang"},
                {"Kim cương", "kimcuong"}, {"Redstone", "redstone"}, {"Lapis", "lapis"},
                {"Ngọc lục bảo", "ngocluc"}, {"Mọi loại quặng", "tatca"}};
        for (int i = 0; i < ores.length; i++) {
            String id = ores[i][1];
            button(ores[i][0], (i % 3) * 104, 118 + (i / 3) * 20, 102, () -> act("dao", id + " " + count()));
        }
        String[][] other = {{"Lấy đá", "da"}, {"Lấy đất", "dat"}, {"Lấy cát", "cat"}};
        for (int i = 0; i < other.length; i++) {
            String id = other[i][1];
            button(other[i][0], i * 78, 180, 76, () -> act("thuthap", id + " " + count()));
        }
        button("Đào hết", 234, 180, 76, () -> act("daohet", ""));
        box(0, 202, 150, blocks, "Tên khối", v -> blocks = v).setHint(Component.literal("Tên khối: stone"));
        button("Khai thác", 154, 202, 66, () -> {
            if (!blocks.isBlank()) act("khaithac", blocks.trim() + " " + count());
        });
        button("Khối đang nhìn", 224, 202, 86, () -> act("khaithac", "nhin " + count()));
    }

    private static String count() { return amount.trim().matches("\\d{1,5}") ? amount.trim() : "64"; }

    private void bagTab() {
        field(0, 52, b -> "Chỉ xem. Bấm chuột vào bot để lấy/thêm đồ.");
    }

    private static String levels = "5";

    private void xpTab() {
        label(0, 56, () -> "EXP chung: " + data.stock().xp() + " điểm");
        label(0, 70, () -> "Cấp hiện tại của bạn: " + minecraft.player.experienceLevel);
        text(0, 95, "Số cấp:");
        box(50, 90, 60, levels, "Số cấp", v -> levels = v);
        button("Lấy số cấp này", 0, 116, 153, () -> xp("lay", levels.trim()));
        button("Gửi số cấp này", 157, 116, 153, () -> xp("gui", levels.trim()));
        button("Lấy hết", 0, 138, 153, () -> xp("lay", "het"));
        button("Gửi hết EXP của tôi", 157, 138, 153, () -> xp("gui", "het"));
        text(0, 166, "EXP bot kiếm được tự vào đây.");
        text(0, 178, "Đồ Mending dưới 10 độ bền được bot sửa bằng EXP này.");
    }

    private void xp(String way, String amount) {
        if (!amount.isEmpty()) stock("khoexp " + way + " " + amount);
    }

    private static String shortCount(long n) {
        return n < 10_000 ? String.valueOf(n) : n < 1_000_000 ? n / 1000 + "k" : n / 1_000_000 + "M";
    }

    private void chestTab() {
        EditBox search = box(0, 50, 98, query, "Tìm", v -> { query = v; stockPage = 0; request(); });
        search.setHint(Component.literal("Tìm vật phẩm"));
        box(102, 50, 40, takeAmount, "Số lượng lấy", v -> takeAmount = v);
        String[] sorts = {"Theo loại", "Nhiều nhất", "Theo tên"};
        button(sorts[sortMode], 146, 50, 64, () -> {
            sortMode = (sortMode + 1) % 3;
            stockPage = 0;
            rebuildWidgets();
        });
        button("<", 214, 50, 18, () -> { stockPage = Math.max(0, stockPage - 1); request(); });
        label(238, 55, () -> (data.stock().page() + 1) + "/" + data.stock().pages());
        button(">", 292, 50, 18, () -> { stockPage = Math.min(data.stock().pages() - 1, stockPage + 1); request(); });
        for (int i = 0; i < 25; i++) {
            int k = i, x = (i % 5) * 62, y = 74 + (i / 5) * 20;
            cells.add(button("", x, y, 60, () -> {
                if (k < data.stock().rows().size()) {
                    picked = data.stock().rows().get(k).id();
                    refresh();
                }
            }));
        }
        button("Lấy theo số", 26, 178, 140, () -> takePicked(takeAmount.trim()));
        button("Lấy 1 stack", 170, 178, 140, () -> takePicked("stack"));
        button("Hút túi đồ", 0, 202, 100, () -> stock("khohut tui"));
        button("Hút đồ đang cầm", 104, 202, 102, () -> stock("khohut tay"));
        pickupButton = button("Tự hút: BẬT", 210, 202, 100, () -> stock("khotudong"));
    }

    private void takePicked(String amount) {
        if (picked >= 0 && !amount.isEmpty()) stock("kholay " + picked + " " + amount);
    }

    private void stock(String line) {
        send(line);
        request();
    }

    @Override
    public void tick() {
        if (++ticks % 20 == 0) request(); // cập nhật mỗi giây
    }

    @Override
    public void removed() { current = null; }

    @Override
    public boolean isPauseScreen() { return false; } // game vẫn chạy để bot làm việc
}
