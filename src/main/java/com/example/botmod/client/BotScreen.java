package com.example.botmod.client;

import com.example.botmod.Net;
import com.google.gson.Gson;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Bảng điều khiển. Chỉ dùng nút, ô nhập và dòng chữ có sẵn của game. */
public class BotScreen extends Screen {
    private static final String[] TABS = {"Bot", "Khu vực", "Công việc", "Túi đồ", "Kho"};
    private static BotScreen current;
    private static Net.Snapshot data = new Net.Snapshot("", List.of());
    private static int tab = 0;
    private static String selected = "";
    // giữ nội dung đã nhập khi đổi tab hoặc đóng bảng
    private static final String[] COORDS = {"", "", "", "", "", ""};
    private static String newName = "", amount = "64", blocks = "";

    private record Label(StringWidget widget, Supplier<String> text) {}
    private final List<Label> labels = new ArrayList<>();
    private final EditBox[] coordBoxes = new EditBox[6];
    private int left, ticks;
    private Button replantButton;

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
            replantButton.setMessage(Component.literal(bot() != null && bot().replant() ? "Trồng: BẬT" : "Trồng: TẮT"));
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
        send("state");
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
        for (int i = 0; i < 6; i++) {
            int k = i;
            label(0, 148 + i * 11, () -> k < data.bots().size()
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
                data = new Net.Snapshot("Hãy điền đủ 6 số", data.bots());
                refresh();
                return;
            }
            act("khuvuc", String.join(" ", COORDS).trim());
        });
        field(0, 154, b -> "Khu vực hiện tại: " + b.area());
    }

    private void workTab() {
        text(0, 56, "Số lượng:");
        box(60, 51, 60, amount, "Số lượng", v -> amount = v);
        button("Dừng việc", 200, 51, 110, () -> act("dung", ""));
        String[][] gather = {{"Gỗ", "go"}, {"Đá", "da"}, {"Đất", "dat"}, {"Cát", "cat"}};
        for (int i = 0; i < gather.length; i++) {
            String id = gather[i][1];
            button(gather[i][0], i * 58, 72, 56, () -> act("thuthap", id + " " + count()));
        }
        replantButton = button("Trồng: TẮT", 234, 72, 76, () -> act("trongcay", ""));
        String[][] ores = {{"Than", "than"}, {"Sắt", "sat"}, {"Đồng", "dong"}, {"Vàng", "vang"}, {"Kim cương", "kimcuong"},
                {"Redstone", "redstone"}, {"Lapis", "lapis"}, {"Ngọc lục", "ngocluc"}, {"Tất cả quặng", "tatca"}};
        for (int i = 0; i < ores.length; i++) {
            String id = ores[i][1];
            button(ores[i][0], (i % 5) * 62, 93 + (i / 5) * 20, 60, () -> act("dao", id + " " + count()));
        }
        button("Đào hết khu vực", 0, 134, 153, () -> act("daohet", ""));
        button("Câu cá", 157, 134, 153, () -> act("cauca", ""));
        text(0, 156, "Khối khác:");
        box(60, 152, 160, blocks, "Tên khối", v -> blocks = v);
        button("Khai thác", 224, 152, 86, () -> { if (!blocks.isBlank()) act("khaithac", blocks.trim() + " " + count()); });
        button("Khai thác khối tôi đang nhìn", 0, 174, 310, () -> act("khaithac", "nhin " + count()));
        field(0, 198, b -> "Đang làm: " + b.job());
    }

    private static String count() { return amount.trim().matches("\\d{1,5}") ? amount.trim() : "64"; }

    private void bagTab() {
        field(0, 50, b -> b.items().isEmpty() ? "Túi trống" : "Chỉ xem. Bấm chuột trái vào bot để lấy/thêm đồ.");
        for (int i = 0; i < 36; i++) {
            int k = i;
            label((i / 18) * 158, 62 + (i % 18) * 9, () -> bot() != null && k < bot().items().size() ? bot().items().get(k) : "");
        }
    }

    private void chestTab() {
        field(0, 56, b -> "Số rương/thùng trong kho: " + b.chests());
        text(0, 74, "Thêm kho bằng lệnh trong chat:");
        text(0, 86, "Nhìn vào rương: !bot kho <tên bot>");
        text(0, 98, "Theo vùng: !bot kho <tên bot> x1 y1 z1 x2 y2 z2");
        button("Cất đồ ngay", 0, 116, 153, () -> act("cat", ""));
        button("Xóa danh sách kho", 157, 116, 153, () -> act("kho", "xoa"));
    }

    @Override
    public void tick() {
        if (++ticks % 20 == 0) send("state"); // cập nhật mỗi giây
    }

    @Override
    public void removed() { current = null; }

    @Override
    public boolean isPauseScreen() { return false; } // game vẫn chạy để bot làm việc
}
