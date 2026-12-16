package hockey.client.ui;

import hockey.client.model.MapNames;
import hockey.common.physics.GameMap;

import javax.swing.DefaultListCellRenderer;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import java.awt.Component;

/** 맵 고르기 콤보 상자. 화면 이름으로 보이고, 고른 항목의 설명을 말풍선으로 띄운다. */
final class MapBox extends JComboBox<GameMap> {
    MapBox() {
        super(GameMap.values());
        setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean selected, boolean focused) {
                JLabel label = (JLabel) super.getListCellRendererComponent(list, value, index, selected, focused);
                if (value instanceof GameMap map) {
                    label.setText(MapNames.label(map));
                    label.setToolTipText(MapNames.description(map));
                }
                return label;
            }
        });
        addActionListener(e -> setToolTipText(MapNames.description(selected())));
        setToolTipText(MapNames.description(selected()));
    }

    GameMap selected() {
        Object item = getSelectedItem();
        return item instanceof GameMap map ? map : GameMap.CLASSIC;
    }
}
