package com.energy.chery_android;

import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;

import com.energy.chery_android.databinding.FragmentFirstBinding;
import com.jd.hybrid.QXWebViewActivity;

import java.util.ArrayList;
import java.util.List;

public class FirstFragment extends Fragment {

    private static final String BRIDGE_TEST_URL = "file:///android_asset/bridge_test.html";
    private static final String DEFAULT_H5_URL = "https://fr-home-charge-web.cheryge.com/";
    // 快捷入口:线上 fr 充电 / 家充 H5(回归测试用)
    private static final String FR_CHARGE_H5_URL = "https://fr-charge-web.cheryge.com";
    private static final String FR_HOME_CHARGE_H5_URL = "https://fr-home-charge-web.cheryge.com/";
    // 记住上次输入的手机号(不写死默认号码:fr 线上 H5 会用它去生产环境登录)
    private static final String PREFS_DEMO = "qx_demo";
    private static final String KEY_LAST_PHONE = "last_phone";

    private FragmentFirstBinding binding;
    private final List<View> vehicleRows = new ArrayList<>();

    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater, ViewGroup container,
            Bundle savedInstanceState
    ) {
        binding = FragmentFirstBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        binding.editUrl.setText(DEFAULT_H5_URL);

        // 默认填充一行车辆输入
        addVehicleRow();

        binding.buttonAddVehicle.setOnClickListener(v -> addVehicleRow());

        binding.buttonEnterH5.setOnClickListener(v -> enterH5());

        // 快捷入口 + 自动填入上次的手机号
        binding.editPhone.setText(requireContext()
                .getSharedPreferences(PREFS_DEMO, android.content.Context.MODE_PRIVATE)
                .getString(KEY_LAST_PHONE, ""));
        binding.buttonEnterFrCharge.setOnClickListener(v -> {
            binding.editUrl.setText(FR_CHARGE_H5_URL);
            enterH5();
        });
        binding.buttonEnterFrHomeCharge.setOnClickListener(v -> {
            binding.editUrl.setText(FR_HOME_CHARGE_H5_URL);
            enterH5();
        });

        // 宿主进度回调测试页;启动参数带 qx_autotest=true 时自动打开并跑测试(真机自动验证用)
        binding.buttonProgressTest.setOnClickListener(v -> openBridgeTest(null));
        Intent launchIntent = requireActivity().getIntent();
        if (launchIntent.getBooleanExtra("qx_autotest", false)) {
            launchIntent.removeExtra("qx_autotest");
            openBridgeTest("autotest");
        } else if (launchIntent.getBooleanExtra("qx_autotest_close", false)) {
            launchIntent.removeExtra("qx_autotest_close");
            openBridgeTest("autotest-close");
        }

//        binding.buttonTest.setOnClickListener(v -> {
//            BridgeHostManager.init();
//            Intent intent = new Intent(requireContext(), QXWebViewActivity.class);
//            intent.putExtra(QXWebViewActivity.EXTRA_URL, BRIDGE_TEST_URL);
//            startActivity(intent);
//        });
    }

    /** @param hash 自动测试用例(autotest / autotest-close),null 表示只打开页面 */
    private void openBridgeTest(String hash) {
        BridgeHostManager.init(requireContext());
        Intent intent = new Intent(requireContext(), QXWebViewActivity.class);
        intent.putExtra(QXWebViewActivity.EXTRA_URL, hash == null ? BRIDGE_TEST_URL : BRIDGE_TEST_URL + "#" + hash);
        startActivity(intent);
    }

    private void addVehicleRow() {
        View row = LayoutInflater.from(requireContext())
                .inflate(R.layout.item_vehicle_input, binding.containerVehicles, false);
        row.findViewById(R.id.button_remove_vehicle).setOnClickListener(v -> removeVehicleRow(row));
        vehicleRows.add(row);
        binding.containerVehicles.addView(row);
        refreshRowTitles();
    }

    private void removeVehicleRow(View row) {
        // 至少保留一行
        if (vehicleRows.size() <= 1) {
            return;
        }
        vehicleRows.remove(row);
        binding.containerVehicles.removeView(row);
        refreshRowTitles();
    }

    private void refreshRowTitles() {
        for (int i = 0; i < vehicleRows.size(); i++) {
            TextView title = vehicleRows.get(i).findViewById(R.id.text_vehicle_title);
            title.setText("车辆 " + (i + 1));
        }
    }

    private void enterH5() {
        String phone = binding.editPhone.getText().toString().trim();
        if (TextUtils.isEmpty(phone)) {
            Toast.makeText(requireContext(), "请输入手机号", Toast.LENGTH_SHORT).show();
            return;
        }

        List<UserSession.Vehicle> vehicles = new ArrayList<>();
        for (View row : vehicleRows) {
            EditText vinEdit = row.findViewById(R.id.edit_vin);
            EditText macEdit = row.findViewById(R.id.edit_mac);
            String vin = vinEdit.getText().toString().trim();
            String mac = macEdit.getText().toString().trim();
            if (TextUtils.isEmpty(vin) && TextUtils.isEmpty(mac)) {
                continue;
            }
            vehicles.add(new UserSession.Vehicle(vin, mac));
        }

        // 记住手机号,下次打开自动填入
        requireContext().getSharedPreferences(PREFS_DEMO, android.content.Context.MODE_PRIVATE)
                .edit().putString(KEY_LAST_PHONE, phone).apply();

        // 写入会话，供 H5 通过桥接读取
        UserSession.getInstance().update(phone, vehicles);

        String url = binding.editUrl.getText().toString().trim();
        if (TextUtils.isEmpty(url)) {
            url = DEFAULT_H5_URL;
        }

        BridgeHostManager.init(requireContext());
        Intent intent = new Intent(requireContext(), QXWebViewActivity.class);
        intent.putExtra(QXWebViewActivity.EXTRA_URL, url);
        startActivity(intent);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        vehicleRows.clear();
        binding = null;
    }
}
