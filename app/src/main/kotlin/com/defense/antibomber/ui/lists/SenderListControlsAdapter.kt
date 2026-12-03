package com.defense.antibomber.ui.lists

import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.RecyclerView
import com.defense.antibomber.data.SenderListType
import org.fossify.messages.databinding.AntibomberSenderListControlsBinding

data class SenderListControlsCallbacks(
    val onAllowPhonebookToggled: (Boolean) -> Unit,
    val onGrantContactsPermissionClick: () -> Unit,
    val onSearchQueryChanged: (String) -> Unit,
    val onAddManualClick: () -> Unit,
    val onAddFromContactsClick: () -> Unit,
)

class SenderListControlsAdapter(
    private val callbacks: SenderListControlsCallbacks,
) : RecyclerView.Adapter<SenderListControlsAdapter.ControlsViewHolder>() {

    private var currentState: SenderListsUiState = SenderListsUiState()

    fun submitState(state: SenderListsUiState) {
        if (currentState == state) return
        currentState = state
        notifyItemChanged(0, PAYLOAD_STATE)
    }

    override fun getItemCount(): Int = 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ControlsViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        val binding = AntibomberSenderListControlsBinding.inflate(inflater, parent, false)
        return ControlsViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ControlsViewHolder, position: Int) {
        holder.bind(currentState)
    }

    override fun onBindViewHolder(
        holder: ControlsViewHolder,
        position: Int,
        payloads: MutableList<Any>,
    ) {
        holder.bind(currentState)
    }

    inner class ControlsViewHolder(
        private val binding: AntibomberSenderListControlsBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        private var isBinding: Boolean = false

        init {
            binding.switchAllowPhonebook.setOnCheckedChangeListener { _, isChecked ->
                if (!isBinding) callbacks.onAllowPhonebookToggled(isChecked)
            }
            binding.btnGrantContactsPermission.setOnClickListener {
                callbacks.onGrantContactsPermissionClick()
            }
            binding.senderSearchInput.doAfterTextChanged { editable ->
                if (!isBinding) callbacks.onSearchQueryChanged(editable?.toString().orEmpty())
            }
            binding.senderSearchInput.setOnEditorActionListener { view, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                    view.clearFocus()
                    true
                } else {
                    false
                }
            }
            binding.btnAddSender.setOnClickListener {
                callbacks.onAddManualClick()
            }
            binding.btnAddFromContacts.setOnClickListener {
                callbacks.onAddFromContactsClick()
            }
        }

        fun bind(state: SenderListsUiState) {
            isBinding = true
            try {
                val isAllowTab = state.selectedTab == SenderListType.ALLOW
                binding.phonebookCard.isVisible = isAllowTab
                binding.blockPriorityCard.isVisible = !isAllowTab

                if (binding.switchAllowPhonebook.isChecked != state.allowPhonebook) {
                    binding.switchAllowPhonebook.isChecked = state.allowPhonebook
                }
                binding.contactsPermissionWarningGroup.isVisible =
                    isAllowTab && state.allowPhonebook && !state.hasContactsPermission

                val currentText = binding.senderSearchInput.text?.toString().orEmpty()
                if (currentText != state.searchQuery) {
                    binding.senderSearchInput.setText(state.searchQuery)
                    binding.senderSearchInput.setSelection(state.searchQuery.length)
                }
            } finally {
                isBinding = false
            }
        }
    }

    companion object {
        private const val PAYLOAD_STATE: String = "payload_state"
    }
}
