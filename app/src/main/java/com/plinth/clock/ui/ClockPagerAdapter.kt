package com.plinth.clock.ui

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView

class ClockPagerAdapter(
    initialPages: List<Pair<ClockPagerPage, View>>
) : RecyclerView.Adapter<ClockPagerAdapter.PageViewHolder>() {

    private val entries = initialPages.toMutableList()

    init {
        setHasStableIds(true)
    }

    override fun getItemCount(): Int = entries.size

    override fun getItemId(position: Int): Long = entries[position].first.ordinal.toLong()

    override fun getItemViewType(position: Int): Int = entries[position].first.ordinal

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageViewHolder {
        val pageView = entries.first { it.first.ordinal == viewType }.second
        (pageView.parent as? ViewGroup)?.removeView(pageView)
        pageView.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        return PageViewHolder(pageView)
    }

    override fun onBindViewHolder(holder: PageViewHolder, position: Int) {
        // Pages are static bound views driven directly by ClockActivity & page controllers.
    }

    fun updateOrder(newEntries: List<Pair<ClockPagerPage, View>>): Boolean {
        if (entries.size == newEntries.size &&
            entries.indices.all { entries[it].first == newEntries[it].first }
        ) {
            return false
        }
        entries.clear()
        entries.addAll(newEntries)
        notifyDataSetChanged()
        return true
    }

    class PageViewHolder(view: View) : RecyclerView.ViewHolder(view)
}
