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
    private static final String[] TABS = {"Bot", "Khu vực", "Công việc", "Túi đồ", "Kho"};
    private static BotScreen current;
    private static Net.Snapshot data = new Net.Snapshot("", List.of(), new Net.Page(List.of(), 0, 1, true));
    private static int tab = 0;
    private static String selected = "";
    // giữ nội dung đã nhập khi đổi tab hoặc đóng bảng
    private static final String[] COORDS = {"", "", "", "", "", ""};
    private static String newName = "", amount = "64", blocks = "";

    private record Label(StringWidget widget, Supplier<String> text) {}
    private final List<Label> labels = new ArrayList<>();
    private final EditBox[] coordBoxes = new EditBox[6];
    private int left, ticks;
    private Button replantButton, armorButton, pickupButton;
    private final List<Button[]> rowButtons = new ArrayList<>();
    private static String itemKey = "", query = "", takeAmount = "64";
    private static int stockPage = 0, workPage = 0;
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
        if (replantButton != null) {
            replantButton.setMessage(Component.literal(bot() != null && bot().replant() ? "Trồng lại cây: BẬT" : "Trồng lại cây: TẮT"));
        }
        if (pickupButton != null) {
            pickupButton.setMessage(Component.literal(data.stock().autoPickup() ? "Tự hút: BẬT" : "Tự hút: TẮT"));
        }
        for (int i = 0; i < rowButtons.size(); i++) {
            for (Button b : rowButtons.get(i)) b.active = i < data.stock().rows().size();
        }
        if (armorButton != null) {
            armorButton.setMessage(Component.literal(bot() != null && bot().autoArmor() ? "Tháo giáp" : "Tự mặc giáp"));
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
        replantButton = null;
        pickupButton = null;
        rowButtons.clear();
        armorButton = null;
        left = width / 2 - 155;
        for (int i = 0; i < TABS.length; i++) {
            int t = i;
            button(TABS[i], i * 62, 6, 60, () -> { tab = t; rebuildWidgets(); }).active = i != tab;
        }
        button("<", 0, 28, 20, () -> cycle(-1));
        button(">", 290, 28, 20, () -> cycle(1));
        label(28, 33, () -> bot() == null ? "Bot: (chưa có)" : "Bot đang chọn: " + selected);

        switch (tab) {
            case 0 -> botTab();
            case 1 -> areaTab();
            case 2 -> workTab();
            case 3 -> bagTab();
            default -> chestTab();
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
        if (tab == 4) return ("view kho " + stockPage + " " + query.trim()).trim();
        return "";
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        String view = viewKey();
        if (view.isEmpty() || !view.equals(itemKey)) return;
        if (tab == 4) { // biểu tượng ở đầu mỗi dòng
            for (int i = 0; i < stacks.size(); i++) graphics.item(stacks.get(i), left, 73 + i * 20);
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
    }

    private void workTab() {
        field(0, 55, b -> "Đang làm: " + b.job());
        button("Dừng việc", 230, 50, 80, () -> act("dung", ""));
        String[] groups = {"Thu thập", "Đào quặng", "Khối riêng", "Việc khác"};
        for (int i = 0; i < groups.length; i++) {
            int g = i;
            button(groups[i], i * 78, 74, 76, () -> { workPage = g; rebuildWidgets(); }).active = i != workPage;
        }
        if (workPage < 3) {
            text(0, 101, "Số lượng:");
            EditBox number = box(60, 96, 60, amount, "Số lượng", v -> amount = v);
            String[] quick = {"16", "64", "256", "1000"};
            for (int i = 0; i < quick.length; i++) {
                String q = quick[i];
                button(q, 130 + i * 45, 96, 43, () -> number.setValue(q));
            }
        }
        switch (workPage) {
            case 0 -> {
                String[][] gather = {{"Chặt gỗ", "go"}, {"Lấy đá", "da"}, {"Lấy đất", "dat"}, {"Lấy cát", "cat"}};
                for (int i = 0; i < gather.length; i++) {
                    String id = gather[i][1];
                    button(gather[i][0], (i % 2) * 157, 122 + (i / 2) * 22, 153, () -> act("thuthap", id + " " + count()));
                }
                replantButton = button("Trồng lại cây: TẮT", 0, 172, 310, () -> act("trongcay", ""));
            }
            case 1 -> {
                String[][] ores = {{"Than", "than"}, {"Sắt", "sat"}, {"Đồng", "dong"}, {"Vàng", "vang"},
                        {"Kim cương", "kimcuong"}, {"Redstone", "redstone"}, {"Lapis", "lapis"},
                        {"Ngọc lục bảo", "ngocluc"}, {"Mọi loại quặng", "tatca"}};
                for (int i = 0; i < ores.length; i++) {
                    String id = ores[i][1];
                    button(ores[i][0], (i % 3) * 104, 122 + (i / 3) * 22, 102, () -> act("dao", id + " " + count()));
                }
            }
            case 2 -> {
                box(0, 122, 224, blocks, "Tên khối", v -> blocks = v).setHint(Component.literal("Tên khối: oak_log stone"));
                button("Khai thác", 228, 122, 82, () -> {
                    if (!blocks.isBlank()) act("khaithac", blocks.trim() + " " + count());
                });
                button("Khai thác loại khối tôi đang nhìn", 0, 146, 310, () -> act("khaithac", "nhin " + count()));
            }
            default -> {
                button("Đào hết khu vực", 0, 100, 310, () -> act("daohet", ""));
                text(0, 122, "Đào mọi khối trong khu vực, kể cả khối đã xây.");
                button("Câu cá", 0, 140, 310, () -> act("cauca", ""));
                text(0, 162, "Đưa bot đến sát mép nước trước khi câu.");
            }
        }
        field(0, 200, b -> "Khu vực: " + b.area());
    }

    private static String count() { return amount.trim().matches("\\d{1,5}") ? amount.trim() : "64"; }

    private void bagTab() {
        field(0, 52, b -> "Chỉ xem. Bấm chuột vào bot để lấy/thêm đồ.");
    }

    private void chestTab() {
        EditBox search = box(0, 50, 126, query, "Tìm", v -> { query = v; stockPage = 0; request(); });
        search.setHint(Component.literal("Tìm vật phẩm"));
        box(130, 50, 56, takeAmount, "Số lượng lấy", v -> takeAmount = v);
        button("<", 192, 50, 18, () -> { stockPage = Math.max(0, stockPage - 1); request(); });
        label(218, 55, () -> "Trang " + (data.stock().page() + 1) + "/" + data.stock().pages());
        button(">", 292, 50, 18, () -> { stockPage = Math.min(data.stock().pages() - 1, stockPage + 1); request(); });
        for (int i = 0; i < 6; i++) {
            int k = i, y = 72 + i * 20;
            label(20, y + 5, () -> k < stacks.size() && k < data.stock().rows().size()
                    ? font.plainSubstrByWidth("x" + data.stock().rows().get(k).count() + "  "
                    + stacks.get(k).getHoverName().getString(), 196) : "");
            rowButtons.add(new Button[]{
                    button("Lấy", 220, y, 38, () -> takeRow(k, takeAmount.trim())),
                    button("1 stack", 262, y, 48, () -> takeRow(k, "stack"))});
        }
        button("Hút túi đồ", 0, 196, 100, () -> stock("khohut tui"));
        button("Hút đồ đang cầm", 104, 196, 102, () -> stock("khohut tay"));
        pickupButton = button("Tự hút: BẬT", 210, 196, 100, () -> stock("khotudong"));
    }

    private void takeRow(int k, String amount) {
        if (k < data.stock().rows().size() && !amount.isEmpty()) {
            stock("kholay " + data.stock().rows().get(k).id() + " " + amount);
        }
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
