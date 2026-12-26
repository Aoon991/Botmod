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
    private static Net.Snapshot data = new Net.Snapshot("", List.of(), List.of());
    private static int tab = 0;
    private static String selected = "";
    // giữ nội dung đã nhập khi đổi tab hoặc đóng bảng
    private static final String[] COORDS = {"", "", "", "", "", ""};
    private static String newName = "", amount = "64", blocks = "";

    private record Label(StringWidget widget, Supplier<String> text) {}
    private final List<Label> labels = new ArrayList<>();
    private final EditBox[] coordBoxes = new EditBox[6];
    private int left, ticks;
    private Button replantButton, assignButton, armorButton;
    private static String depotName = "", itemKey = "";
    private static int chestIndex = 0;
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
            replantButton.setMessage(Component.literal(bot() != null && bot().replant() ? "Trồng: BẬT" : "Trồng: TẮT"));
        }
        if (assignButton != null) {
            assignButton.setMessage(Component.literal(assigned() ? "Bỏ gán khỏi bot này" : "Gán cho bot này"));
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
        assignButton = null;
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
    }

    /** Hỏi server dữ liệu mới, kèm vật phẩm nếu đang ở tab Túi đồ hoặc Kho. */
    private void request() {
        String view = viewKey();
        send(view.isEmpty() ? "state" : view);
    }

    private String viewKey() {
        if (tab == 3 && bot() != null) return "view bot " + selected;
        if (tab == 4 && depot() != null) return "view kho " + depotName + " " + chestIndex;
        return "";
    }

    private static Net.DepotInfo depot() {
        for (Net.DepotInfo d : data.depots()) if (d.name().equals(depotName)) return d;
        if (data.depots().isEmpty()) return null;
        depotName = data.depots().get(0).name();
        chestIndex = 0;
        return data.depots().get(0);
    }

    private void cycleDepot(int step) {
        int n = data.depots().size();
        if (n == 0) return;
        int i = 0;
        for (int k = 0; k < n; k++) if (data.depots().get(k).name().equals(depotName)) i = k;
        depotName = data.depots().get(Math.floorMod(i + step, n)).name();
        chestIndex = 0;
        refresh();
        request();
    }

    private void cycleChest(int step) {
        if (depot() == null || depot().chests().isEmpty()) return;
        chestIndex = Math.floorMod(chestIndex + step, depot().chests().size());
        refresh();
        request();
    }

    private static boolean assigned() { return bot() != null && bot().kho().contains(depotName); }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        String view = viewKey();
        if (view.isEmpty() || !view.equals(itemKey)) return;
        int top = tab == 3 ? 66 : 94;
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
                data = new Net.Snapshot("Hãy điền đủ 6 số", data.bots(), data.depots());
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
        field(0, 52, b -> "Chỉ xem. Bấm chuột vào bot để lấy/thêm đồ.");
    }

    private void chestTab() {
        button("<", 0, 50, 20, () -> cycleDepot(-1));
        label(24, 55, () -> depot() == null ? "Chưa có kho" : "Kho: " + depotName);
        button(">", 132, 50, 20, () -> cycleDepot(1));
        assignButton = button("Gán cho bot", 156, 50, 154, () -> {
            if (depot() != null) act(assigned() ? "bokho" : "gankho", depotName);
        });
        button("<", 0, 71, 20, () -> cycleChest(-1));
        label(24, 76, () -> depot() == null || depot().chests().isEmpty() ? ""
                : (chestIndex + 1) + "/" + depot().chests().size() + "  "
                + depot().chests().get(Math.min(chestIndex, depot().chests().size() - 1)));
        button(">", 290, 71, 20, () -> cycleChest(1));
        label(0, 120, () -> depot() == null ? "Tạo kho: nhìn vào rương, gõ !bot kho <tên kho>" : "");
        button("Cất đồ ngay", 0, 206, 153, () -> act("cat", ""));
        button("Xóa kho này", 157, 206, 153, () -> { if (depot() != null) send("kho " + depotName + " xoa"); });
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
