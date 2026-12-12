package ui;

import javafx.scene.control.TableCell;
import javafx.scene.control.TextField;

import java.util.Locale;

/** 用于 SetInputRow 的小数重量编辑单元格（支持 2.5kg 等）。 */
public class SetDoubleEditingCell extends TableCell<SetInputRow, Double> {
    private final TextField textField = new TextField();

    public SetDoubleEditingCell() {
        textField.setOnAction(e -> commit());
        textField.focusedProperty().addListener((obs, wasFocused, isNowFocused) -> {
            if (!isNowFocused) {
                commit();
            }
        });
    }

    private void commit() {
        try {
            commitEdit(Double.parseDouble(textField.getText().trim()));
        } catch (NumberFormatException ex) {
            cancelEdit();
        }
    }

    @Override
    public void startEdit() {
        super.startEdit();
        if (getItem() != null) {
            textField.setText(format(getItem()));
            setGraphic(textField);
            setText(null);
            textField.selectAll();
        }
    }

    @Override
    public void cancelEdit() {
        super.cancelEdit();
        setText(getItem() == null ? "" : format(getItem()));
        setGraphic(null);
    }

    @Override
    protected void updateItem(Double item, boolean empty) {
        super.updateItem(item, empty);
        if (empty) {
            setText(null);
            setGraphic(null);
        } else if (isEditing()) {
            setText(null);
            setGraphic(textField);
        } else {
            setText(item == null ? "" : format(item));
            setGraphic(null);
        }
    }

    private String format(double value) {
        if (Math.abs(value - Math.rint(value)) < 1e-9) {
            return String.valueOf((long) Math.rint(value));
        }
        return String.format(Locale.ROOT, "%.2f", value).replaceAll("0+$", "").replaceAll("\\.$", "");
    }
}
