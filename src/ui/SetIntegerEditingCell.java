package ui;

import javafx.scene.control.TableCell;
import javafx.scene.control.TextField;

/**
 * 用于SetInputRow的整数编辑单元格
 */
public class SetIntegerEditingCell extends TableCell<SetInputRow, Integer> {
    private final TextField textField = new TextField();

    public SetIntegerEditingCell() {
        textField.setOnAction(e -> {
            try {
                commitEdit(Integer.parseInt(textField.getText()));
            } catch (NumberFormatException ex) {
                cancelEdit();
            }
        });
        textField.focusedProperty().addListener((obs, wasFocused, isNowFocused) -> {
            if (!isNowFocused) {
                try {
                    commitEdit(Integer.parseInt(textField.getText()));
                } catch (NumberFormatException ex) {
                    cancelEdit();
                }
            }
        });
    }

    @Override
    public void startEdit() {
        super.startEdit();
        if (getItem() != null) {
            textField.setText(getItem().toString());
            setGraphic(textField);
            setText(null);
            textField.selectAll();
        }
    }

    @Override
    public void cancelEdit() {
        super.cancelEdit();
        setText(getItem() != null ? getItem().toString() : "");
        setGraphic(null);
    }

    @Override
    protected void updateItem(Integer item, boolean empty) {
        super.updateItem(item, empty);
        if (empty) {
            setText(null);
            setGraphic(null);
        } else {
            if (isEditing()) {
                setText(null);
                setGraphic(textField);
            } else {
                setText(item != null ? item.toString() : "");
                setGraphic(null);
            }
        }
    }
}

